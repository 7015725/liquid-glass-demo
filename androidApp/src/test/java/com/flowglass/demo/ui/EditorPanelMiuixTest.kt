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
                ui.click("编辑描述", dialog = true)
                ui.await("编辑描述面板应打开") { ui.hasTag("description-editor", dialog = true) }

                val density = ui.activity.resources.displayMetrics.density
                val surface = ui.nodes(dialog = true).first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "editor-panel-surface"
                }.boundsInRoot
                val title = ui.nodes(dialog = true).first { "编辑描述" in it.text() }.boundsInRoot
                val field = ui.nodes(dialog = true).first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "description-editor"
                }.boundsInRoot
                val placeholder = ui.nodes(dialog = true).first { "写下这条指令的说明…" in it.text() }.boundsInRoot
                val save = ui.nodes(dialog = true).first { "保存描述" in it.labels() }.boundsInRoot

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

                ui.type("description-editor", "  连上耳机后自动播报  ", dialog = true)
                assertFalse("输入正文后占位符应立即隐藏", ui.hasTextContaining("写下这条指令的说明…", dialog = true))
                ui.click("保存描述", dialog = true)
                assertFalse("点击完成后应关闭面板", ui.hasTag("editor-panel", dialog = true))
                assertEquals("连上耳机后自动播报", requireNotNull(state.find(cmd.id)).desc)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
