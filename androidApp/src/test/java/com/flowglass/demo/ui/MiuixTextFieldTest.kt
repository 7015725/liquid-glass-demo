package com.flowglass.demo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Miuix core component regressions (text field, input filter, press card long-press, segmented
 * tabs, and command card switch). Run inside one @Test so Robolectric's between-test looper reset
 * does not orphan Compose's AndroidUiDispatcher.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixTextFieldTest {
    @Test
    fun miuixCoreComponentsAcceptInputLongPressTabsAndSwitchToggle() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX

            var textValue by mutableStateOf("")
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    ParameterTextField(textValue, "parameter-field", { textValue = it })
                }
            }.use { ui ->
                ui.type("parameter-field", "你好")
                assertEquals("你好", ui.fieldText("parameter-field"))
                assertEquals("你好", textValue)
            }

            var digitsValue by mutableStateOf("")
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    ThemedTextField(
                        digitsValue,
                        { digitsValue = it },
                        Modifier.testTag("number-field"),
                        singleLine = true,
                        inputTransformation = digitsOnly(4),
                    )
                }
            }.use { ui ->
                ui.type("number-field", "a1b22c333")
                assertEquals("1223", ui.fieldText("number-field"))
                assertEquals("1223", digitsValue)
            }

            var pressedAt: Offset? = null
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    PressCard(onLongPress = { pressedAt = it }) { T("样本卡片") }
                }
            }.use { ui ->
                val node = ui.nodes().last { "样本卡片" in it.text() }
                ui.accessibilityLongPress(node)
                ui.pump(2)
                assertNotNull("Miuix 模式下长按菜单必须仍能拿到锚点", pressedAt)
            }

            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    var selected by remember { mutableStateOf(0) }
                    GlassSegmented(
                        options = listOf("严格", "宽松"),
                        selected = selected,
                        backdrop = rememberLayerBackdrop(),
                        onSelect = { selected = it },
                    )
                }
            }.use { ui ->
                assertTrue(ui.hasTextContaining("严格"))
                assertTrue(ui.hasTextContaining("宽松"))
                fun node(tag: String) = ui.nodes().single {
                    it.config.contains(SemanticsProperties.TestTag) && it.config[SemanticsProperties.TestTag] == tag
                }
                val track = node("segmented-track").boundsInRoot
                val tabs = node("segmented-tabs").boundsInRoot
                val expected = 3f * ui.activity.resources.displayMetrics.density
                assertTrue(
                    "轨道必须在左/上/右/下留出 3dp 内边距（实际 t=$track b=$tabs）",
                    tabs.left - track.left >= expected - 1f &&
                        tabs.top - track.top >= expected - 1f &&
                        track.right - tabs.right >= expected - 1f &&
                        track.bottom - tabs.bottom >= expected - 1f,
                )
            }

            val state = AppState()
            val cmd = state.create(auto = true)
            state.addItem(
                cmd.id,
                CommandSection.TRIGGERS,
                CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.screen_on" },
            )
            state.setEnabled(cmd.id, false)
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    Box(Modifier.fillMaxSize()) {
                        CommandCard(requireNotNull(state.find(cmd.id)), state, Modifier)
                        PermissionPromptHost(state)
                    }
                }
            }.use { ui ->
                ui.touch(ui.tagNode("command-toggle-${cmd.id}"))
                assertTrue("点按开关必须开启指令", state.find(cmd.id)!!.enabled)
                assertNull("点按开关不能误打开编辑器", state.editing)
                assertFalse("启动服务期间不得闪出监听服务未启动", ui.hasLabel("监听服务未启动"))

                ui.touch(ui.tagNode("command-toggle-${cmd.id}"))
                assertFalse("再次点按必须关闭指令", state.find(cmd.id)!!.enabled)
                assertNull("关闭开关也不能打开编辑器", state.editing)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
