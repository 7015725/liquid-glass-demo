package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * COUI shell, theme registration and control smoke tests. All scenarios run sequentially inside
 * one @Test so Robolectric does not reset the main looper between ScreenHarness instances.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CouiShellAndThemeUiTest {
    @Test
    fun couiThemeShellControlsAndSettingsSmoke() {
        val context: Context = RuntimeEnvironment.getApplication()
        val beforePref = AppearanceSettings.readUiStyle(context)
        val beforeStyle = AppStyle.current
        try {
            AppearanceSettings.writeUiStyle(context, UiStyle.COUI)
            assertEquals(UiStyle.COUI, AppearanceSettings.readUiStyle(context))
            context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().remove("ui_style").commit()
            assertEquals(UiStyle.MIUIX, AppearanceSettings.readUiStyle(context))

            // 1. Shell: four tabs, menu, settings navigation and flat settings rows.
            AppStyle.current = UiStyle.COUI
            ScreenHarness { FlowGlassApp() }.use { ui ->
                ui.await("COUI 必须渲染悬浮底部导航", 7_000) { ui.hasTag("bottom-navigation") }
                assertTrue("COUI 概览页必须渲染", ui.hasTextContaining("自动化引擎"))
                val tabs = ui.nodes().filter {
                    it.config.getOrNull(SemanticsProperties.Role) == Role.Tab
                }
                assertEquals("COUI 必须渲染 4 个导航项", 4, tabs.size)
                ui.click("自动指令")
                ui.pump(12)
                assertTrue(
                    "自动指令页必须渲染",
                    ui.hasTextContaining("仅已开启") || ui.hasTextContaining("还没有自动指令"),
                )
                ui.click("设置")
                ui.pump(12)
                assertTrue(
                    "设置页必须渲染",
                    ui.hasTextContaining("界面风格") || ui.hasTextContaining("运行环境"),
                )
            }

            // 2. Style page: list COUI as a peer option, switch from GLASS, remember the choice.
            AppStyle.current = UiStyle.GLASS
            ScreenHarness {
                SettingsHost(AppState(), SettingsPage.UiStyle)
            }.use { ui ->
                assertTrue("界面风格页必须列出液态玻璃", ui.hasTextContaining("液态玻璃"))
                assertTrue("界面风格页必须列出 Miuix", ui.hasTextContaining("Miuix"))
                assertTrue("界面风格页必须列出 COUI", ui.hasTextContaining("COUI"))
                assertTrue("必须保留三套风格说明", ui.hasTextContaining("各套风格共用"))
                ui.click("COUI")
                ui.pump(12)
                assertEquals(UiStyle.COUI, AppStyle.current)
                assertEquals(UiStyle.COUI, AppearanceSettings.readUiStyle(context))
            }

            // 3. COUI primitives: switch, slider, segmented, matte field, card and menu.
            AppStyle.current = UiStyle.COUI
            val checked = mutableStateOf(false)
            val value = mutableStateOf(0.25f)
            val segment = mutableStateOf(0)
            val field = mutableStateOf("")
            var menuClicks = 0
            ScreenHarness {
                CouiThemeRoot {
                    Column(
                        Modifier.fillMaxSize().background(C.Bg).padding(16.dp),
                    ) {
                        CouiSwitch(
                            checked = checked.value,
                            onCheckedChange = { checked.value = it },
                            modifier = Modifier.testTag("coui-switch"),
                            label = "测试开关",
                        )
                        CouiSlider(
                            value = value.value,
                            onValueChange = { value.value = it },
                            valueRange = 0f..1f,
                            modifier = Modifier.testTag("coui-slider"),
                        )
                        CouiSegmented(
                            options = listOf("一", "二", "三"),
                            selected = segment.value,
                            modifier = Modifier.testTag("coui-seg"),
                            onSelect = { segment.value = it },
                        )
                        CouiTextField(
                            value = field.value,
                            onValueChange = { field.value = it },
                            modifier = Modifier.testTag("coui-field"),
                            singleLine = true,
                            placeholder = "输入内容",
                        )
                        CouiMenuSurface(
                            items = listOf(
                                MenuItemSpec(label = "测试菜单项", icon = Ic.Check) { menuClicks++ },
                            ),
                            onDismiss = {},
                            modifier = Modifier.testTag("coui-menu"),
                        )
                    }
                }
            }.use { ui ->
                assertTrue("开关必须渲染", ui.hasTag("coui-switch"))
                assertTrue("滑块必须渲染", ui.hasTag("coui-slider"))
                assertTrue("分段器必须渲染", ui.hasTag("coui-seg"))
                assertTrue("输入框必须渲染", ui.hasTag("coui-field"))
                assertTrue("菜单必须渲染", ui.hasTag("coui-menu"))

                ui.click("测试开关")
                ui.pump(8)
                assertTrue("点击整行必须切换 COUI 开关", checked.value)

                ui.type("coui-field", "流光")
                ui.pump(8)
                assertEquals("COUI 输入框必须回写文本", "流光", field.value)

                ui.click("二")
                ui.pump(12)
                assertEquals("COUI 分段器必须切换选项", 1, segment.value)

                ui.click("测试菜单项")
                ui.pump(8)
                assertEquals("COUI 菜单项必须可点击", 1, menuClicks)
            }
        } finally {
            AppStyle.current = beforeStyle
            AppearanceSettings.writeUiStyle(context, beforePref)
        }
    }
}
