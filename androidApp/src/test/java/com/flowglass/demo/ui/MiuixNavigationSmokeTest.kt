package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Miuix shell smoke tests (style prefs, four-tab navigation, search overlay, style subpage, and
 * editor draft). Kept in one @Test method so Robolectric does not reset the main looper between
 * ScreenHarness instances and orphan Compose's AndroidUiDispatcher.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixNavigationSmokeTest {
    @Test
    fun miuixShellNavigationSearchSettingsAndEditorSmoke() {
        val context: Context = RuntimeEnvironment.getApplication()
        val beforePref = AppearanceSettings.readUiStyle(context)
        val beforeStyle = AppStyle.current
        try {
            AppearanceSettings.writeUiStyle(context, UiStyle.MIUIX)
            assertEquals(UiStyle.MIUIX, AppearanceSettings.readUiStyle(context))
            AppearanceSettings.writeUiStyle(context, UiStyle.GLASS)
            assertEquals(UiStyle.GLASS, AppearanceSettings.readUiStyle(context))
            context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().remove("ui_style").commit()
            assertEquals(UiStyle.MIUIX, AppearanceSettings.readUiStyle(context))

            AppStyle.current = UiStyle.MIUIX
            ScreenHarness { FlowGlassApp() }.use { ui ->
                assertTrue("Miuix 模式必须渲染底部导航", ui.hasTag("bottom-navigation"))
                assertTrue("概览页必须渲染", ui.hasTextContaining("自动化引擎"))
                fun tab(label: String) = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                        label in (it.text() + it.labels() + it.children.flatMap { child -> child.text() + child.labels() })
                }
                ui.touch(tab("自动指令"))
                ui.pump(8)
                assertTrue(
                    "自动指令页必须渲染",
                    ui.hasTextContaining("仅已开启") || ui.hasTextContaining("还没有自动指令"),
                )
                ui.touch(ui.labelNode("搜索"))
                ui.pump(16)
                assertTrue("搜索层必须打开", ui.hasTag("command-search"))
                ui.type("command-search", "abc")
                assertEquals("abc", ui.fieldText("command-search"))
                ui.touch(ui.labelNode("关闭搜索"))
                ui.pump(16)
                assertFalse("关闭搜索必须退出搜索层", ui.hasTag("command-search"))

                ui.touch(tab("一键指令"))
                ui.pump(8)
                assertTrue(
                    "一键指令页必须渲染",
                    ui.hasTextContaining("置顶") || ui.hasTextContaining("还没有一键指令"),
                )
                ui.touch(tab("设置"))
                ui.pump(8)
                assertTrue("设置页必须渲染", ui.hasTextContaining("运行环境"))
            }

            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    SettingsHost(AppState(), SettingsPage.UiStyle)
                }
            }.use { ui ->
                assertTrue("设置子页必须渲染风格说明", ui.hasTextContaining("液态玻璃"))
                assertTrue("必须列出 Miuix", ui.hasTextContaining("Miuix"))
                assertTrue("必须保留切换说明", ui.hasTextContaining("切换后立即应用到整个 App"))
                ui.click("Miuix")
                assertEquals(UiStyle.MIUIX, AppStyle.current)
            }

            val state = AppState()
            val cmd = state.create(auto = true)
            state.addItem(
                cmd.id,
                CommandSection.CONDITIONS,
                CommandCatalog.options(CommandSection.CONDITIONS).single { it.typeId == "condition.charging" },
            )
            state.setConditionMatch(cmd.id, com.flowglass.engine.MatchMode.NONE)
            state.openEditor(cmd.id)
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    CommandEditorHost(state)
                }
            }.use { ui ->
                assertTrue("编辑器必须渲染 Miuix 标题框", ui.hasTag("editor-name"))
                assertTrue("编辑器必须渲染启用开关", ui.hasTag("editor-toggle"))
                assertTrue("自动监听标题应固定为自动监听", ui.hasLabel("自动监听"))
                assertFalse("关闭状态不得同时出现未启用徽标", ui.hasLabel("未启用"))
                assertTrue("条件匹配必须渲染为 Miuix 选择行", ui.hasLabel("条件匹配"))
                assertTrue("条件匹配第三项必须使用不截断的四字文案", ui.hasLabel("都不满足"))
                assertFalse("旧的五字文案不应再出现在界面", ui.hasLabel("全部不满足"))
                ui.type("editor-name", "Miuix 指令")
                assertEquals("Miuix 指令", state.editorTitleDraft)
            }
        } finally {
            AppStyle.current = beforeStyle
            AppearanceSettings.writeUiStyle(context, beforePref)
        }
    }
}
