package com.flowglass.demo.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import com.flowglass.demo.system.log.ChannelStatus
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.DiagnosticLogStore
import com.flowglass.demo.system.log.HttpDirection
import com.flowglass.demo.system.log.HttpLogEntry
import com.flowglass.demo.system.log.LogSettings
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
import android.os.Looper
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LogChannelViewerUiTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun viewerLoadsTailLinesFiltersByKeywordAndRequiresConfirmationBeforeClearing() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply { scriptLogEnabled = true }
        val store = DiagnosticLogStore(
            rootDir = temp.newFolder("viewer-script"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        store.log(DiagnosticChannel.SCRIPT, DiagnosticLevel.INFO, "JS", "script-alpha-marker")
        store.log(DiagnosticChannel.SCRIPT, DiagnosticLevel.WARN, "JS", "script-beta-other")
        store.flushAll(2_000L)
        try {
            ScreenHarness {
                LogChannelViewerPage(
                    channel = DiagnosticChannel.SCRIPT,
                    diagnostics = store,
                    settings = settings,
                    onBack = {},
                )
            }.use { h ->
                h.await("脚本通道行必须加载") {
                    h.hasTextContaining("script-alpha-marker") && h.hasTextContaining("script-beta-other")
                }

                // Keyword search filters visible lines.
                h.type("log-search", "alpha")
                h.await("关键词筛选应只保留匹配行") {
                    h.hasTextContaining("script-alpha-marker") && !h.hasTextContaining("script-beta-other")
                }
                h.type("log-search", "")
                h.await("清空关键词后应恢复全部行") {
                    h.hasTextContaining("script-beta-other")
                }

                // Cancel clear: lines remain intact.
                h.click("清空该通道")
                h.await("应弹出清空确认框") { h.hasLabel("确认清空", dialog = true) }
                h.click("取消", dialog = true)
                assertTrue(h.hasTextContaining("script-alpha-marker"))

                // Confirm clear: old lines disappear and fresh cleared header appears.
                h.click("清空该通道")
                h.await("再次弹出清空确认框") { h.hasLabel("确认清空", dialog = true) }
                h.click("确认清空", dialog = true)
                h.await("清空后应展示新段首") { h.hasTextContaining("===== cleared ") }
                assertFalse(h.hasTextContaining("script-alpha-marker"))
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun httpChannelShowsStructuredDetailDialogCopiesLineAndExposesBodySwitchAndDropBadge() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            httpLogEnabled = true
            httpLogIncludeBodyAndHeaders = true
        }
        val root = temp.newFolder("viewer-http")
        val store = DiagnosticLogStore(
            rootDir = root,
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        store.logHttp(
            HttpLogEntry(
                direction = HttpDirection.OUTBOUND,
                method = "POST",
                url = "https://example.com/hook?token=secret-query-123",
                statusCode = 201,
                durationMs = 84L,
                requestHeaders = mapOf("Authorization" to "Bearer secret-header-jwt", "X-Trace" to "t1"),
                responseHeaders = mapOf("Content-Type" to "application/json"),
                requestBody = """{"hello":"world"}""",
                responseBody = """{"ok":true}""",
                traceId = "trace-http-01",
            ),
        )
        store.flushAll(2_000L)
        try {
            ScreenHarness {
                LogChannelViewerPage(
                    channel = DiagnosticChannel.HTTP,
                    diagnostics = store,
                    settings = settings,
                    readStatus = {
                        ChannelStatus(
                            channel = DiagnosticChannel.HTTP,
                            enabled = true,
                            fileCount = 1,
                            totalBytes = 512L,
                            droppedCount = 7L,
                            activeFile = File(root, "http/2023-11-14.log"),
                        )
                    },
                    onBack = {},
                )
            }.use { h ->
                h.await("HTTP 通道应展示结构化摘要与丢弃徽章") {
                    h.hasTextContaining("出站 POST · 201 · 84ms") &&
                        h.hasTextContaining("已丢弃 7 条") &&
                        h.hasTextContaining("启用 HTTP 请求") &&
                        h.hasTextContaining("记录 HTTP 请求头与正文")
                }

                // Clicking the HTTP line opens structured detail dialog with redacted URL & headers.
                h.click("出站 POST · 201 · 84ms")
                h.await("应弹出 HTTP 请求详情弹窗") {
                    h.hasTextContaining("HTTP 请求详情", dialog = true) &&
                        h.hasTextContaining("token=***", dialog = true) &&
                        h.hasTextContaining("Authorization=***", dialog = true) &&
                        h.hasTextContaining("trace-http-01", dialog = true)
                }
                assertFalse(h.hasTextContaining("secret-header-jwt", dialog = true))

                // Copy single line places raw line in system clipboard.
                h.click("复制此行", dialog = true)
                val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                assertTrue("复制的日志行应包含脱敏后的地址", copied.contains("token=***"))
                assertFalse("复制的日志行不得包含原文凭据", copied.contains("secret-header-jwt"))

                // Toggling secondary HTTP body/headers switch persists to LogSettings.
                h.click("记录 HTTP 请求头与正文")
                assertFalse(LogSettings(app).httpLogIncludeBodyAndHeaders)
            }
        } finally {
            store.close()
        }
    }

    @Test
    fun miuixStyleRendersChannelViewerAndTogglesChannelSwitch() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply { hookLogEnabled = false }
        val store = DiagnosticLogStore(
            rootDir = temp.newFolder("viewer-miuix"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        val beforeStyle = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    LogChannelViewerPage(
                        channel = DiagnosticChannel.HOOK,
                        diagnostics = store,
                        settings = settings,
                        onBack = {},
                    )
                }
            }.use { h ->
                h.await("Miuix 风格应展示通道标题与本地存储说明") {
                    h.hasTextContaining("方法钩子") &&
                        h.hasTextContaining("不参与系统云备份")
                }
                h.click("启用方法钩子")
                assertEquals(true, LogSettings(app).hookLogEnabled)
            }
        } finally {
            AppStyle.current = beforeStyle
            shadowOf(Looper.getMainLooper()).idle()
            store.close()
        }
    }
}
