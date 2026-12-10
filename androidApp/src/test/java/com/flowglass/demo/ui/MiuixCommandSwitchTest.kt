package com.flowglass.demo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Miuix switches must receive the tap; the card's gesture guard is only for the glass thumb. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MiuixCommandSwitchTest {
    @Test
    fun tappingTheCardSwitchTogglesWithoutOpeningTheEditor() {
        val before = AppStyle.current
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(
            cmd.id,
            CommandSection.TRIGGERS,
            CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.screen_on" },
        )
        state.setEnabled(cmd.id, false)
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    Box(Modifier.fillMaxSize()) {
                        CommandCard(requireNotNull(state.find(cmd.id)), state, Modifier)
                        PermissionPromptHost(state)
                    }
                }
            }.use { ui ->
                val switch = ui.tagNode("command-toggle-${cmd.id}")
                ui.touch(switch)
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
