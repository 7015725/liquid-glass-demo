package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.quickpanel.QuickPanelGrid
import com.flowglass.demo.system.quickpanel.QuickPanelPreset
import com.flowglass.demo.system.quickpanel.QuickPanelSlot
import com.flowglass.demo.system.quickpanel.QuickPanelStore
import com.flowglass.engine.BuiltInComponents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-440dpi")
class QuickPanelParamFieldTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun quickPanelFieldListsPresetsSelectsIdAndShowsMissingWarning() {
        val p1 = QuickPanelPreset(id = "qp_one", name = "日常工具", grid = QuickPanelGrid.GRID_3X3)
        val p2 = QuickPanelPreset(
            id = "qp_two",
            name = "驾驶模式",
            grid = QuickPanelGrid.GRID_2X2,
            slots = listOf(QuickPanelSlot(index = 0, cmdId = 1L, label = "导航")),
        )
        QuickPanelStore.save(context, listOf(p1, p2))

        val spec = requireNotNull(BuiltInComponents.registry().find("action.quick_panel"))
            .params.single { it.key == "panelId" }

        var chosen = "qp_deleted"
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize()) {
                    ParamField(spec = spec, current = chosen, tag = "param-panelId", onValue = { chosen = it })
                }
            }
        }.use { ui ->
            assertTrue("已删除预设应给出醒目警示", ui.hasTextContaining("已删除"))
            assertTrue(ui.hasLabel("日常工具"))
            assertTrue(ui.hasLabel("驾驶模式"))
            ui.click("选择快捷面板：驾驶模式")
            assertEquals("qp_two", chosen)
        }

        val item = CommandItem(
            id = 1L,
            name = "打开快捷面板",
            parameter = "qp_two",
            ic = Ic.Grid,
            typeId = "action.quick_panel",
        )
        assertEquals("打开快捷面板：驾驶模式", item.display)

        QuickPanelStore.save(context, emptyList())
    }
}
