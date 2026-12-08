package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The command editor is the densest screen; in Miuix mode its title field and enable switch must
 * be the native controls, and editing the title must still flow into the editor draft. Kept as
 * its own class because the harness isolates Compose scenarios per class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixEditorSmokeTest {
    @Test
    fun editorTitleUsesMiuixFieldAndWritesTheDraft() {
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
                assertTrue("编辑器必须渲染 Miuix 标题框", ui.hasTag("editor-name"))
                assertTrue("编辑器必须渲染启用开关", ui.hasTag("editor-toggle"))

                ui.type("editor-name", "Miuix 指令")
                assertEquals("输入必须写入标题草稿", "Miuix 指令", state.editorTitleDraft)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
