package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.clipboard.ClipboardCaptureSource
import com.flowglass.demo.system.clipboard.ClipboardEntry
import com.flowglass.demo.system.clipboard.ClipboardHistoryStore
import com.flowglass.demo.system.clipboard.ClipboardOverlayScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ClipboardOverlayMiuixTest {
    private var savedStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.MIUIX
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
    }

    @Test
    fun miuixClipboardSheetRendersNativeHostAndDismissesThroughSheetCallback() {
        val app = RuntimeEnvironment.getApplication()
        val store = ClipboardHistoryStore(app)
        try {
            store.record(
                ClipboardEntry(
                    changedAt = System.currentTimeMillis(),
                    changedAtText = "刚刚",
                    packageName = "",
                    userId = 0,
                    mimeType = "text/plain",
                    label = "",
                    content = "Miuix 浮窗测试内容",
                    contentLength = "Miuix 浮窗测试内容".length,
                    source = ClipboardCaptureSource.FOREGROUND,
                    truncated = false,
                ),
            )
            var closes = 0
            var finished = 0
            ScreenHarness {
                MiuixTheme(
                    colors = miuixColorScheme(C.palette, dark = false),
                    textStyles = MiuixTextStyles,
                ) {
                    ClipboardOverlayScreen(
                        store = store,
                        refreshTick = 0,
                        canInsert = false,
                        onClose = { closes++ },
                        onCopy = {},
                        onInsert = {},
                        onDismissFinished = { finished++ },
                    )
                }
            }.use { harness ->
                harness.await("Miuix 浮窗应显示剪贴板内容与紧凑标题") {
                    val all = harness.nodes(false) + harness.nodes(true)
                    all.any { node -> node.text().any { "Miuix 浮窗测试内容" in it } } &&
                        all.none { node -> node.text().contains("全部") } &&
                        all.any { node -> node.text().contains("全局剪贴板") }
                }
                val all = harness.nodes(false) + harness.nodes(true)
                assertTrue("应显示全局剪贴板标题", all.any { node -> node.text().contains("全局剪贴板") })
                assertTrue("应移除筛选标签分页", all.none { node ->
                    node.text().any {
                        it == "已置顶" || it.startsWith("已置顶 ") || it == "链接" || it == "一键指令"
                    }
                })
                assertTrue("顶部不应显示条数/保留天数小字", all.none { node ->
                    node.text().any { it.contains("保留 7 天") || it.contains("仅本机") || it.contains("36 条") }
                })
                assertTrue("底部提示和清空未置顶应已移除", all.none { node ->
                    node.text().any {
                        it.contains("轻点输入 · 长按看全文") || it.contains("轻点复制 · 长按看全文") ||
                            it.contains("清空未置顶") || it.contains("清空全部") || it.contains("再点一次清空")
                    }
                })
                val searchTrigger = all.first { "搜索" in it.labels() }
                val searchClick = generateSequence(searchTrigger) { it.parent }
                    .first { it.config.getOrNull(SemanticsActions.OnClick) != null }
                requireNotNull(searchClick.config[SemanticsActions.OnClick].action).invoke()
                harness.await("Miuix 搜索框应使用原生 TextField 并自动聚焦") {
                    (harness.nodes(false) + harness.nodes(true)).any { node ->
                        node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Focused) == true &&
                            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText) != null
                    }
                }
                val close = all.first { "关闭" in it.labels() }
                val clickable = generateSequence(close) { it.parent }
                    .first { it.config.getOrNull(SemanticsActions.OnClick) != null }
                requireNotNull(clickable.config[SemanticsActions.OnClick].action).invoke()
                harness.await("关闭 Miuix 面板应先请求关闭再等待退场完成") {
                    closes == 1 && finished == 1
                }
                assertEquals(1, closes)
                assertEquals(1, finished)
            }
        } finally {
            store.close()
        }
    }
}
