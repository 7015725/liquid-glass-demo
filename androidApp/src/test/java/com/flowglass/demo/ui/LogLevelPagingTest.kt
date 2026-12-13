package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.log.AppLogStore
import com.flowglass.demo.system.log.LogExport
import com.flowglass.demo.system.log.LogFilter
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FG-EDIT-09: a page requested under the old level must not be appended after the level changed.
 * The old request is suspended so the new first page is already on screen when it returns;
 * only rows of the current query may be added.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LogLevelPagingTest {

    @Test
    fun aPageFromTheOldLevelIsDroppedAfterTheLevelChanges() {
        LogSettings(RuntimeEnvironment.getApplication()).level = TraceLevel.DEBUG
        val source = PagedSource(debugRows = 3, errorRows = 1)
        val store = AppLogStore(RuntimeEnvironment.getApplication())
        try {
            ScreenHarness {
                LogCenterPage(
                    store, AppState(),
                    queryLogs = source::query,
                    countLogs = source::count,
                    pageSize = 2,
                    exportFile = ::testExportFile,
                    initialShowExecutionTrace = true,
                    levelPicker = { _, onSelect ->
                        EditorPill("选择错误级别", "测试选择错误级别") {
                            onSelect(TraceLevel.ERROR)
                        }
                    },
                )
            }.use { h ->
                assertTrue("调试级别首屏必须加载", h.waitFor { h.hasTextContaining("debug-old-000") })
                assertTrue("还有更多页时才出现加载更多", h.hasLabel("加载更多日志"))

                h.click("加载更多日志")
                assertTrue("旧分页请求必须已经发出", h.waitFor { source.started.isCompleted })

                // Change the level while the debug page is still in flight: DEBUG -> ERROR.
                h.click("选择错误级别")
                assertTrue("切级别后必须先显示新级别结果", h.waitFor {
                    h.hasTextContaining("error-new-000") && h.hasLabel("全部已加载")
                })

                source.release.complete(Unit)
                assertTrue("旧分页必须已经返回", h.waitFor { source.finished.isCompleted })

                assertFalse(
                    "切换级别后旧分页的低级别行不能插入新结果",
                    h.hasTextContaining("debug-old-"),
                )
                assertTrue("错误级别的行必须仍在", h.hasTextContaining("error-new-000"))
                assertTrue("计数与列表必须一致", h.hasLabel("全部已加载"))
                val exported = h.exportJson().orEmpty()
                assertTrue(exported.contains("error-new-000"))
                assertFalse(exported.contains("debug-old-"))
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun aNormalSecondPageStillAppends() {
        LogSettings(RuntimeEnvironment.getApplication()).level = TraceLevel.DEBUG
        val source = PagedSource(debugRows = 3, errorRows = 1, blockSecondPage = false)
        val store = AppLogStore(RuntimeEnvironment.getApplication())
        try {
            ScreenHarness {
                LogCenterPage(
                    store, AppState(),
                    queryLogs = source::query,
                    countLogs = source::count,
                    pageSize = 2,
                    exportFile = ::testExportFile,
                    initialShowExecutionTrace = true,
                    levelPicker = { _, onSelect ->
                        EditorPill("选择错误级别", "测试选择错误级别") {
                            onSelect(TraceLevel.ERROR)
                        }
                    },
                )
            }.use { h ->
                assertTrue(h.waitFor { h.hasTextContaining("debug-old-000") })
                h.click("加载更多日志")
                assertTrue("同条件下的第二页必须继续追加", h.waitFor { h.hasTextContaining("debug-old-002") })
                assertTrue("两页都到齐后显示全部已加载", h.hasLabel("全部已加载"))
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun aPageFromBeforeClearCannotRepopulateTheListOrExport() {
        LogSettings(RuntimeEnvironment.getApplication()).level = TraceLevel.DEBUG
        val source = PagedSource(debugRows = 3, errorRows = 0)
        val store = AppLogStore(RuntimeEnvironment.getApplication())
        try {
            ScreenHarness {
                LogCenterPage(
                    store, AppState(),
                    queryLogs = source::query,
                    countLogs = source::count,
                    pageSize = 2,
                    exportFile = ::testExportFile,
                    initialShowExecutionTrace = true,
                    levelPicker = { _, onSelect ->
                        EditorPill("选择错误级别", "测试选择错误级别") {
                            onSelect(TraceLevel.ERROR)
                        }
                    },
                )
            }.use { h ->
                assertTrue(h.waitFor { h.hasTextContaining("debug-old-000") })
                h.click("加载更多日志")
                assertTrue("清空前的请求必须已拿到旧结果", h.waitFor { source.started.isCompleted })

                source.cleared = true
                h.click("清空日志")
                assertTrue("清空日志必须先二次确认", h.waitFor { h.hasLabel("确认清空", dialog = true) })
                h.click("确认清空", dialog = true)
                assertTrue("必须先显示清空后的首页", h.waitFor { h.hasLabel("暂无日志") })

                source.release.complete(Unit)
                assertTrue("清空前的请求必须已经返回", h.waitFor { source.finished.isCompleted })
                assertTrue("清空后迟到的分页不得重新填充日志", h.hasLabel("暂无日志"))
                assertEquals("导出同样不得含清空前的日志", "[]", h.exportJson())
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun pendingFirstPageCannotShareAndLaterExportsIncludeTheNewSecondPage() {
        LogSettings(RuntimeEnvironment.getApplication()).level = TraceLevel.DEBUG
        val source = PagedSource(debugRows = 1, errorRows = 3, blockErrorFirstPage = true)
        val store = AppLogStore(RuntimeEnvironment.getApplication())
        try {
            ScreenHarness {
                LogCenterPage(
                    store, AppState(),
                    queryLogs = source::query,
                    countLogs = source::count,
                    pageSize = 2,
                    exportFile = ::testExportFile,
                    initialShowExecutionTrace = true,
                    levelPicker = { _, onSelect ->
                        EditorPill("选择错误级别", "测试选择错误级别") {
                            onSelect(TraceLevel.ERROR)
                        }
                    },
                )
            }.use { h ->
                assertTrue(h.waitFor { h.hasTextContaining("debug-old-000") })
                val previousExport = requireNotNull(h.exportAction())

                h.click("选择错误级别")
                assertTrue("新筛选的首页查询必须已进入悬挂点", h.waitFor { source.errorFirstStarted.isCompleted })
                assertFalse("在尝试导出前不得释放首页", source.releaseErrorFirst.isCompleted)

                // Invoke the real Compose export callback retained from the previous frame. Merely
                // checking that the new row has no action would miss an already dispatched click.
                previousExport()
                h.pump()
                assertNull("首页还未返回，旧导出回调不得启动系统分享", shadowOf(h.activity).nextStartedActivity)
                assertNull("等待首页期间导出行不得可点击", h.exportAction())
                assertTrue("首页未到应显示加载中", h.hasLabel("正在加载日志…"))
                assertFalse("待查首页不等于确认无日志", h.hasLabel("暂无日志"))
                assertFalse("待查首页不等于全部已加载", h.hasLabel("全部已加载"))

                source.releaseErrorFirst.complete(Unit)
                assertTrue("释放后必须可导出新筛选的首页", h.waitFor { h.hasTextContaining("error-new-001") })
                h.click("导出日志")
                assertEquals(
                    listOf("error-new-000", "error-new-001", "error-new-002"),
                    h.sharedMessages(),
                )

                val firstPageExport = requireNotNull(h.exportAction())
                h.click("加载更多日志")
                assertTrue("新筛选第二页必须追加", h.waitFor { h.hasTextContaining("error-new-002") })
                // Even a callback obtained on the first page must read the latest completed rows.
                firstPageExport()
                h.pump()
                assertEquals(
                    listOf("error-new-000", "error-new-001", "error-new-002"),
                    h.sharedMessages(),
                )
            }
        } finally {
            store.close()
        }
    }

    private fun ScreenHarness.exportAction(): (() -> Boolean)? =
        nodes().first { "导出日志" in it.text() }.let { label ->
            generateSequence(label) { it.parent }
                .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.action }
        }

    private fun ScreenHarness.sharedMessages(): List<String> =
        JSONArray(requireNotNull(sharedJson()) { "应启动系统分享" }).let { rows ->
            List(rows.length()) { rows.getJSONObject(it).getString("message") }
        }

    private fun ScreenHarness.exportJson(): String? {
        click("导出日志")
        return sharedJson()
    }

    private fun ScreenHarness.sharedJson(): String? {
        val chooser = awaitShare() ?: return null
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            ?: return null
        assertEquals("application/zip", send.type)
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)
            ?: return null
        val bytes = activity.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        var json: String? = null
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val content = zip.readBytes().toString(Charsets.UTF_8)
                if (entry.name == "logs.json") json = content
            }
        }
        return json
    }

    private fun ScreenHarness.awaitShare(): Intent? {
        var result: Intent? = null
        waitFor(5_000) {
            result = shadowOf(activity).nextStartedActivity
            result != null
        }
        return result
    }

    private fun testExportFile(
        context: Context,
        events: List<TraceEvent>,
        filter: LogFilter,
    ): Uri {
        val file = File(context.cacheDir, "test-logs.zip")
        file.writeBytes(LogExport.buildZip(events, filter, 1_700_000_002_000L))
        return Uri.fromFile(file)
    }

    /** Delays only the second debug page, so the level can change while it is in flight. */
    private class PagedSource(
        private val debugRows: Int,
        private val errorRows: Int,
        private val blockSecondPage: Boolean = true,
        private val blockErrorFirstPage: Boolean = false,
    ) {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val errorFirstStarted = CompletableDeferred<Unit>()
        val releaseErrorFirst = CompletableDeferred<Unit>()
        @Volatile var cleared = false

        suspend fun query(filter: LogFilter): List<TraceEvent> {
            return when {
                cleared -> emptyList()
                filter.minLevel == TraceLevel.DEBUG && filter.offset == 0 ->
                    (0 until minOf(filter.limit, debugRows)).map { debug(it) }
                filter.minLevel == TraceLevel.ERROR -> {
                    if (filter.offset == 0 && blockErrorFirstPage) {
                        errorFirstStarted.complete(Unit)
                        releaseErrorFirst.await()
                    }
                    (filter.offset until minOf(filter.offset + filter.limit, errorRows)).map { error(it) }
                }
                filter.minLevel == TraceLevel.DEBUG -> {
                    val page = (filter.offset until minOf(filter.offset + filter.limit, debugRows)).map { debug(it) }
                    started.complete(Unit)
                    if (blockSecondPage) release.await()
                    finished.complete(Unit)
                    page
                }
                else -> emptyList()
            }
        }

        fun count(filter: LogFilter): Int = when {
            cleared -> 0
            filter.minLevel == TraceLevel.DEBUG -> debugRows
            filter.minLevel == TraceLevel.ERROR -> errorRows
            else -> 0
        }

        private fun debug(index: Int) = TraceEvent(
            traceId = "trace-debug-$index",
            atEpochMs = 1_000L + index,
            kind = TraceKind.RUN,
            status = TraceStatus.INFO,
            level = TraceLevel.DEBUG,
            message = "debug-old-%03d".format(index),
        )

        private fun error(index: Int) = TraceEvent(
            traceId = "trace-error-$index",
            atEpochMs = 2_000L + index,
            kind = TraceKind.RUN,
            status = TraceStatus.FAILURE,
            level = TraceLevel.ERROR,
            message = "error-new-%03d".format(index),
        )
    }
}
