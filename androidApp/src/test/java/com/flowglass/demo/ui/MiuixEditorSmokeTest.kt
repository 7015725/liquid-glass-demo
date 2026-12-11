package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        state.addItem(
            cmd.id,
            CommandSection.CONDITIONS,
            CommandCatalog.options(CommandSection.CONDITIONS).single { it.typeId == "condition.charging" },
        )
        state.setConditionMatch(cmd.id, com.flowglass.engine.MatchMode.NONE)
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
                assertTrue("关闭状态不得再重复显示未启用标签", ui.hasLabel("自动监听已关闭"))
                assertFalse("关闭状态不得同时出现未启用徽标", ui.hasLabel("未启用"))
                assertTrue("条件匹配必须渲染为 Miuix 选择行", ui.hasLabel("条件匹配"))
                assertTrue("条件匹配第三项必须使用不截断的四字文案", ui.hasLabel("都不满足"))
                assertFalse("旧的五字文案不应再出现在界面", ui.hasLabel("全部不满足"))

                ui.type("editor-name", "Miuix 指令")
                assertEquals("输入必须写入标题草稿", "Miuix 指令", state.editorTitleDraft)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
