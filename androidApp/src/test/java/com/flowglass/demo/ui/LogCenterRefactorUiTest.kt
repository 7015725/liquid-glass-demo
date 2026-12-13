package com.flowglass.demo.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import com.flowglass.demo.system.log.AppLogStore
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.DiagnosticLogStore
import com.flowglass.demo.system.log.LogFilter
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LogCenterRefactorUiTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun switchesToDiagnosticChannelsTabTogglesChannelAndOpensViewer() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            enabled = true
            level = TraceLevel.INFO
            httpLogEnabled = false
            scriptLogEnabled = true
        }
        val audit = AppLogStore(app, settings)
        val diag = DiagnosticLogStore(
            rootDir = temp.newFolder("center-tabs"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        diag.log(DiagnosticChannel.SCRIPT, DiagnosticLevel.INFO, "JS", "diag-overview-sample")
        diag.flushAll(2_000L)
        try {
            ScreenHarness {
                LogCenterPage(
                    store = audit,
                    state = AppState(),
                    diagnostics = diag,
                )
            }.use { h ->
                h.await("应显示顶部分段切换") {
                    h.hasLabel("执行追踪") && h.hasLabel("诊断通道")
                }
                assertTrue("执行追踪页应包含 SAF 保存入口", h.hasLabel("保存 ZIP 到文件"))

                h.click("诊断通道")
                h.await("应列出全部 5 个诊断通道并显示统计与本机存储说明") {
                    h.hasTextContaining("应用调试") &&
                        h.hasTextContaining("HTTP 请求") &&
                        h.hasTextContaining("脚本输出") &&
                        h.hasTextContaining("方法钩子") &&
                        h.hasTextContaining("崩溃日志") &&
                        h.hasTextContaining("1 个文件") &&
                        h.hasTextContaining("不随系统云备份")
                }

                // Toggle HTTP channel directly from the overview list.
                h.click("启用HTTP 请求")
                assertTrue("切换开关后应立即开启 HTTP 通道", LogSettings(app).httpLogEnabled)

                // Click HTTP channel row to open LogChannelViewerPage and return.
                h.click("HTTP 请求")
                h.await("点击通道行应进入通道查看页") { h.hasLabel("返回日志中心") }
                h.click("返回日志中心")
                h.await("返回后应回到诊断通道列表") { h.hasTextContaining("崩溃日志") }
            }
        } finally {
            audit.clear()
            audit.close()
            diag.close()
        }
    }

    @Test
    fun clearingAuditLogsRequiresConfirmationAndPreservesRowsOnCancel() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val audit = AppLogStore(app, settings)
        audit.clear()
        audit.record(
            TraceEvent(
                traceId = "trace-clear-01",
                atEpochMs = System.currentTimeMillis(),
                kind = TraceKind.ACTION,
                status = TraceStatus.SUCCESS,
                level = TraceLevel.INFO,
                message = "audit-clear-target-row",
            ),
        )
        assertTrue(audit.flush(2_000L))
        try {
            ScreenHarness {
                LogCenterPage(store = audit, state = AppState())
            }.use { h ->
                h.await("首屏应加载执行追踪记录") { h.hasTextContaining("audit-clear-target-row") }

                // Cancel clear: row must remain in UI and database.
                h.click("清空日志")
                h.await("清空日志必须先弹出二次确认框") { h.hasLabel("确认清空", dialog = true) }
                h.click("取消", dialog = true)
                assertTrue("取消清空后列表记录不得消失", h.hasTextContaining("audit-clear-target-row"))
                assertEquals(1, audit.count(LogFilter(minLevel = TraceLevel.TRACE, limit = 10)))

                // Confirm clear: database and UI must become empty.
                h.click("清空日志")
                h.await("再次弹出清空确认框") { h.hasLabel("确认清空", dialog = true) }
                h.click("确认清空", dialog = true)
                h.await("确认清空后应显示暂无日志") {
                    h.hasLabel("暂无日志") && audit.count(LogFilter(minLevel = TraceLevel.TRACE, limit = 10)) == 0
                }
                assertFalse(h.hasTextContaining("audit-clear-target-row"))
            }
        } finally {
            audit.clear()
            audit.close()
        }
    }

    @Test
    fun shorteningRetentionRequiresConfirmationAndTrimsOnlyAfterConfirm() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            enabled = true
            level = TraceLevel.TRACE
            retentionDays = 14
        }
        val now = System.currentTimeMillis()
        val audit = AppLogStore(app, settings)
        val diagRoot = temp.newFolder("center-retention")
        val expiredDiagDir = File(diagRoot, "app").apply { mkdirs() }
        val expiredDiagFile = File(expiredDiagDir, "2020-01-01.log").apply {
            writeText("old diagnostic line\n")
            setLastModified(now - 30L * 86_400_000L)
        }
        val diag = DiagnosticLogStore(
            rootDir = diagRoot,
            settings = settings,
            clock = { now },
            zone = TimeZone.getTimeZone("UTC"),
            fallbackLog = { _, _ -> },
        )
        audit.clear()
        audit.record(
            TraceEvent(
                traceId = "old-10d",
                atEpochMs = now - 10L * 86_400_000L,
                kind = TraceKind.ACTION,
                status = TraceStatus.SUCCESS,
                level = TraceLevel.INFO,
                message = "old-10d-row",
            ),
        )
        audit.record(
            TraceEvent(
                traceId = "fresh-1h",
                atEpochMs = now - 3_600_000L,
                kind = TraceKind.ACTION,
                status = TraceStatus.SUCCESS,
                level = TraceLevel.INFO,
                message = "fresh-1h-row",
            ),
        )
        assertTrue(audit.flush(2_000L))
        try {
            ScreenHarness {
                LogCenterPage(
                    store = audit,
                    state = AppState(),
                    retentionPicker = { _, onSelect ->
                        EditorPill("缩短到七天", "测试缩短到七天") { onSelect(7) }
                    },
                    diagnostics = diag,
                )
            }.use { h ->
                h.await("首屏加载两条记录") {
                    h.hasTextContaining("old-10d-row") && h.hasTextContaining("fresh-1h-row")
                }

                // Cancel shortening: preference, audit rows, and expired diagnostic files stay untouched.
                h.click("缩短到七天")
                h.await("缩短保留期必须弹出确认框") { h.hasLabel("确认缩短", dialog = true) }
                h.click("取消", dialog = true)
                assertEquals(14, LogSettings(app).retentionDays)
                assertEquals(
                    2,
                    audit.count(LogFilter(minLevel = TraceLevel.TRACE, kinds = setOf(TraceKind.ACTION), limit = 10)),
                )
                assertTrue("取消缩短时不得清理旧诊断文件", expiredDiagFile.exists())

                // Confirm shortening: preference updates, expired audit row and expired diagnostic file are trimmed.
                h.click("缩短到七天")
                h.await("再次弹出缩短确认框") { h.hasLabel("确认缩短", dialog = true) }
                h.click("确认缩短", dialog = true)
                h.await("确认后超期记录与过期诊断文件应被清理") {
                    LogSettings(app).retentionDays == 7 &&
                        audit.count(LogFilter(minLevel = TraceLevel.TRACE, kinds = setOf(TraceKind.ACTION), limit = 10)) == 1 &&
                        !expiredDiagFile.exists()
                }
                assertFalse(h.hasTextContaining("old-10d-row"))
                assertTrue(h.hasTextContaining("fresh-1h-row"))
            }
        } finally {
            audit.clear()
            audit.close()
            diag.close()
        }
    }

    @Test
    fun traceDetailPageCopiesFullTraceAndMiuixStyleSupportsDualTabs() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            enabled = true
            level = TraceLevel.TRACE
        }
        val audit = AppLogStore(app, settings)
        val diag = DiagnosticLogStore(
            rootDir = temp.newFolder("center-miuix"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            fallbackLog = { _, _ -> },
        )
        audit.clear()
        audit.record(
            TraceEvent(
                traceId = "trace-copy-9988",
                atEpochMs = System.currentTimeMillis(),
                kind = TraceKind.RUN,
                status = TraceStatus.SUCCESS,
                level = TraceLevel.INFO,
                ruleName = "演示规则",
                message = "trace-copy-marker",
                detail = "step-detail",
            ),
        )
        assertTrue(audit.flush(2_000L))
        val beforeStyle = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    LogCenterPage(
                        store = audit,
                        state = AppState(),
                        diagnostics = diag,
                    )
                }
            }.use { h ->
                h.await("Miuix 风格下应加载执行追踪行") { h.hasTextContaining("trace-copy-marker") }
                h.click("trace-copy-marker")
                h.await("点击日志行应进入链路详情并展示复制链路按钮") {
                    h.hasLabel("复制链路") && h.hasTextContaining("trace-copy-marker")
                }
                h.click("复制链路")
                val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                assertTrue("复制链路应包含 traceId", copied.contains("trace-copy-9988"))
                assertTrue("复制链路应包含事件消息", copied.contains("trace-copy-marker"))

                h.click("返回日志列表")
                h.await("返回后应可切到诊断通道") { h.hasLabel("诊断通道") }
                h.click("诊断通道")
                h.await("Miuix 风格下应渲染 5 个诊断通道") { h.hasTextContaining("应用调试") }
            }
        } finally {
            AppStyle.current = beforeStyle
            shadowOf(Looper.getMainLooper()).idle()
            audit.clear()
            audit.close()
            diag.close()
        }
    }
}
