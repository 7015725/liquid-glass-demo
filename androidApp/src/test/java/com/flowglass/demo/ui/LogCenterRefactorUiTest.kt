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
    fun unifiedLogCenterExposesSingleMasterSwitchAndOpensChannelViewer() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            setAllLoggingEnabled(true)
            level = TraceLevel.INFO
        }
        val audit = AppLogStore(app, settings)
        val diag = DiagnosticLogStore(
            rootDir = temp.newFolder("center-unified"),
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
                h.await("统一日志中心应展示总开关与全部 6 类日志入口") {
                    h.hasLabel("启用日志记录") &&
                        h.hasLabel("导出日志") &&
                        h.hasLabel("清空全部日志") &&
                        h.hasLabel("执行追踪") &&
                        h.hasTextContaining("应用调试") &&
                        h.hasTextContaining("HTTP 请求") &&
                        h.hasTextContaining("脚本输出") &&
                        h.hasTextContaining("方法钩子") &&
                        h.hasTextContaining("崩溃日志") &&
                        h.hasTextContaining("不参与系统云备份")
                }
                // Only one switch on the entire page — no per-channel toggles, no raw-event or HTTP body toggles, no dual tabs.
                assertFalse("不应再有诊断通道分页标签", h.hasLabel("诊断通道"))
                assertFalse("不应再有记录事件正文开关", h.hasLabel("记录事件正文"))
                assertFalse("不应再有 HTTP 请求头与正文开关", h.hasLabel("记录 HTTP 请求头与正文"))
                assertFalse("不应再有独立通道开关", h.hasLabel("启用HTTP 请求"))

                // Toggling the single master switch turns off execution trace and all 5 channels together.
                h.click("启用日志记录")
                assertFalse(LogSettings(app).enabled)
                DiagnosticChannel.entries.forEach { ch ->
                    assertFalse("总开关关闭后 ${ch.name} 必须关闭", LogSettings(app).isChannelEnabled(ch))
                }
                h.click("启用日志记录")
                assertTrue(LogSettings(app).enabled)
                DiagnosticChannel.entries.forEach { ch ->
                    assertTrue("总开关重新开启后 ${ch.name} 必须开启", LogSettings(app).isChannelEnabled(ch))
                }

                // Single export entry opens choice dialog (share or save to file).
                h.click("导出日志")
                h.await("导出日志应弹出方式选择框") {
                    h.hasLabel("直接分享 ZIP", dialog = true) && h.hasLabel("保存 ZIP 到文件", dialog = true)
                }
                h.click("取消", dialog = true)

                // Clicking a diagnostic channel opens the pure LogChannelViewerPage (no switches).
                h.click("脚本输出")
                h.await("点击分类行应直接进入通道查看页并展示日志") {
                    h.hasTextContaining("diag-overview-sample") && h.hasLabel("清空该通道")
                }
                assertFalse("通道详情页不应包含独立开关", h.hasTextContaining("启用脚本输出"))
            }
        } finally {
            audit.clear()
            audit.close()
            diag.close()
        }
    }

    @Test
    fun clearingAllLogsRequiresConfirmationAndClearsAuditAndDiagnostics() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            setAllLoggingEnabled(true)
            level = TraceLevel.TRACE
        }
        val audit = AppLogStore(app, settings)
        val diag = DiagnosticLogStore(
            rootDir = temp.newFolder("center-clear-all"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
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
        diag.log(DiagnosticChannel.APP, DiagnosticLevel.INFO, "App", "diag-clear-target")
        assertTrue(audit.flush(2_000L))
        diag.flushAll(2_000L)
        try {
            ScreenHarness {
                LogCenterPage(store = audit, state = AppState(), diagnostics = diag)
            }.use { h ->
                h.await("首屏应显示 1 条执行追踪") { h.hasTextContaining("1 条") }

                // Cancel clear: row must remain in database.
                h.click("清空全部日志")
                h.await("清空全部日志必须先弹出二次确认框") { h.hasLabel("确认清空", dialog = true) }
                h.click("取消", dialog = true)
                assertEquals(1, audit.count(LogFilter(minLevel = TraceLevel.TRACE, limit = 10)))

                // Confirm clear: clears both SQLite execution trace and diagnostic channels.
                h.click("清空全部日志")
                h.await("再次弹出清空确认框") { h.hasLabel("确认清空", dialog = true) }
                h.click("确认清空", dialog = true)
                h.await("确认清空后执行追踪应归零") {
                    audit.count(LogFilter(minLevel = TraceLevel.TRACE, limit = 10)) == 0 &&
                        h.hasTextContaining("暂无日志")
                }
                val afterDiag = diag.readChannelTail(DiagnosticChannel.APP).lines.joinToString("\n") { it.text }
                assertFalse("确认清空后诊断日志旧行应被清理", afterDiag.contains("diag-clear-target"))
            }
        } finally {
            audit.clear()
            audit.close()
            diag.close()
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
                h.await("首屏加载两条执行追踪") {
                    h.hasLabel("缩短到七天") && h.hasTextContaining("2 条")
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
            }
        } finally {
            audit.clear()
            audit.close()
            diag.close()
        }
    }

    @Test
    fun traceDetailPageCopiesFullTraceAndMiuixStyleRendersUnifiedLogCenter() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            setAllLoggingEnabled(true)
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
                h.await("Miuix 风格下应渲染统一日志中心与全部 5 个诊断通道") {
                    h.hasLabel("启用日志记录") &&
                        h.hasLabel("执行追踪") &&
                        h.hasTextContaining("应用调试") &&
                        h.hasTextContaining("崩溃日志")
                }
                h.click("执行追踪")
                h.await("进入执行追踪子页后应加载追踪行") { h.hasTextContaining("trace-copy-marker") }
                h.click("trace-copy-marker")
                h.await("点击日志行应进入链路详情并展示复制链路按钮") {
                    h.hasLabel("复制链路") && h.hasTextContaining("trace-copy-marker")
                }
                h.click("复制链路")
                val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                assertTrue("复制链路应包含 traceId", copied.contains("trace-copy-9988"))
                assertTrue("复制链路应包含事件消息", copied.contains("trace-copy-marker"))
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
