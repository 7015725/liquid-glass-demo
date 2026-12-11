package com.flowglass.demo.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The editor side panels must keep their inner padding and top-aligned multiline description input. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class EditorPanelMiuixTest {
    @Test
    fun miuixPanelRendersItsContent() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    EditorGlassPanel(rememberLayerBackdrop(), "面板", bottom = true, onClose = {}) {
                        T("面板内容")
                    }
                }
            }.use { ui ->
                assertTrue("Miuix 面板必须显示", ui.hasTag("editor-panel"))
                assertTrue("Miuix 面板必须渲染内容", ui.hasTextContaining("面板内容"))
                val density = ui.activity.resources.displayMetrics.density
                val panel = ui.nodes().first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "editor-panel"
                }.boundsInRoot
                val surface = ui.nodes().first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "editor-panel-surface"
                }.boundsInRoot
                val content = ui.nodes().first { "面板内容" in it.text() }.boundsInRoot
                // Entrance scale starts at 0.96f while ShadowChoreographer is paused in Robolectric.
                val unscaledMarginDp = ((panel.width - surface.width / 0.96f) / 2f) / density
                assertTrue("面板单侧外边距应为 16dp 而非双倍 32dp，实际=${unscaledMarginDp}dp",
                    unscaledMarginDp in 15f..17f)
                assertTrue("面板内容左侧必须保留 16dp 内边距，实际=${(content.left - surface.left) / density}dp",
                    content.left - surface.left >= 15f * density)
                assertTrue("面板内容底部必须保留 16dp 内边距，实际=${(surface.bottom - content.bottom) / density}dp",
                    surface.bottom - content.bottom >= 15f * density)
            }
        } finally {
            AppStyle.current = before
        }
    }

    @Test
    fun descriptionDialogKeepsCardPaddingAndTopAlignedMultilineField() {
        val before = AppStyle.current
        val state = AppState()
        val cmd = state.create(auto = true)
        state.openEditor(cmd.id)
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    CommandEditorHost(state)
                }
            }.use { ui ->
                ui.click("更多")
                ui.click("编辑描述")
                ui.await("编辑描述面板应打开") { ui.hasTag("description-editor") }

                val density = ui.activity.resources.displayMetrics.density
                val surface = ui.nodes().first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "editor-panel-surface"
                }.boundsInRoot
                val title = ui.nodes().first { "编辑描述" in it.text() }.boundsInRoot
                val field = ui.nodes().first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "description-editor"
                }.boundsInRoot
                val placeholder = ui.nodes().first { "写下这条指令的说明…" in it.text() }.boundsInRoot
                val save = ui.nodes().first { "保存描述" in it.labels() }.boundsInRoot

                assertTrue("标题左侧不能贴死卡片边缘", title.left - surface.left >= 15f * density)
                assertTrue("输入框左右必须保留面板内边距",
                    field.left - surface.left >= 15f * density && surface.right - field.right >= 15f * density)
                assertTrue("底部按钮不能贴死卡片底边和右边",
                    surface.bottom - save.bottom >= 15f * density && surface.right - save.right >= 15f * density)
                assertTrue("多行描述框应保持至少 4 行高度，实际=${field.height / density}dp",
                    field.height >= 96f * density)
                assertTrue(
                    "多行占位符必须顶部对齐而不是垂直居中，offset=${(placeholder.top - field.top) / density}dp",
                    placeholder.top - field.top <= 20f * density,
                )

                ui.type("description-editor", "  连上耳机后自动播报  ")
                assertFalse("输入正文后占位符应立即隐藏", ui.hasTextContaining("写下这条指令的说明…"))
                ui.click("保存描述")
                assertFalse("点击完成后应关闭面板", ui.hasTag("editor-panel"))
                assertEquals("连上耳机后自动播报", requireNotNull(state.find(cmd.id)).desc)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
