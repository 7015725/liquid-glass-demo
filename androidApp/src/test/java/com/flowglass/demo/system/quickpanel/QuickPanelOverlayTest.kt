package com.flowglass.demo.system.quickpanel

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.EditorFollowupUiHarness
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.miuixColorScheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-440dpi")
class QuickPanelOverlayTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun oneTap(id: Long, title: String) = Cmd(
        id = id,
        auto = false,
        ic = Ic.Bolt,
        title = title,
        desc = "",
        actions = emptyList(),
    )

    @Test
    fun triggerFailsClearlyWhenOverlayPermissionMissingOrPresetNotFound() {
        runBlocking {
            ShadowSettings.setCanDrawOverlays(false)
            val noPerm = QuickPanelOverlay.trigger(context, "")
            assertEquals(StepStatus.FAILURE, noPerm.status)
            assertTrue(noPerm.detail.contains("悬浮窗权限"))

            ShadowSettings.setCanDrawOverlays(true)
            QuickPanelStore.save(context, emptyList())
            val empty = QuickPanelOverlay.trigger(context, "")
            assertEquals(StepStatus.FAILURE, empty.status)
            assertTrue(empty.detail.contains("尚未创建"))

            val preset = QuickPanelStore.createNew(context)
            val missing = QuickPanelOverlay.trigger(context, "qp_missing")
            assertEquals(StepStatus.FAILURE, missing.status)
            assertTrue(missing.detail.contains("未找到"))
            QuickPanelStore.delete(context, preset.id)
        }
    }

    @Test
    fun overlayContentRendersBoundSlotsOverridesTitleAndTriggersCallbacks() {
        val cmd1 = oneTap(101L, "手电筒开关")
        val cmd2 = oneTap(102L, "一键静音")
        val preset = QuickPanelPreset(
            id = "qp_demo",
            name = "常用工具",
            grid = QuickPanelGrid.GRID_2X2,
            slots = listOf(
                QuickPanelSlot(index = 0, cmdId = 101L, label = "照明"),
                QuickPanelSlot(index = 1, cmdId = 102L),
                QuickPanelSlot(index = 2, cmdId = 999L),
            ),
        )
        var clicked: QuickPanelSlot? = null
        var dismissed = false
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Box(Modifier.fillMaxSize()) {
                    QuickPanelOverlayContent(
                        preset = preset,
                        commandsById = mapOf(101L to cmd1, 102L to cmd2),
                        onTriggerSlot = { clicked = it },
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }.use { ui ->
            assertTrue(ui.hasLabel("常用工具"))
            assertTrue("自定义槽位名称应覆盖原指令名", ui.hasLabel("照明"))
            assertTrue("留空槽位名称应显示指令名", ui.hasLabel("一键静音"))
            assertTrue("已删除指令应明确提示", ui.hasLabel("已删除"))

            ui.click("照明")
            assertEquals(101L, clicked?.cmdId)

            ui.click("关闭快捷面板")
            assertTrue(dismissed)
        }
    }
}
