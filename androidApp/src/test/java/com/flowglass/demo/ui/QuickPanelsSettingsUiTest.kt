package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.quickpanel.QuickPanelGrid
import com.flowglass.demo.system.quickpanel.QuickPanelPosition
import com.flowglass.demo.system.quickpanel.QuickPanelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-440dpi")
class QuickPanelsSettingsUiTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearStore() {
        QuickPanelStore.save(context, emptyList())
    }

    @Test
    fun settingsMainShowsQuickPanelsEntryAndEmptyPageCreatesPreset() {
        val state = AppState()
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.Main)
                }
            }
        }.use { ui ->
            assertTrue("设置首页功能设置组应包含快捷面板入口", ui.hasLabel("快捷面板"))
        }

        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.QuickPanels)
                }
            }
        }.use { ui ->
            assertTrue(ui.hasLabel("新建快捷面板"))
            ui.click("新建快捷面板")
            assertEquals(SettingsPage.QuickPanelEditor, state.settingsPage)
            assertNotNull(state.activeQuickPanelId)
            assertEquals(1, QuickPanelStore.load(context).size)
        }
    }

    @Test
    fun editorChangesGridPositionAndBindsOneTapCommand() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.rename(oneTap.id, "一键手电筒")
        val preset = QuickPanelStore.createNew(context)
        state.activeQuickPanelId = preset.id

        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.QuickPanelEditor)
                }
            }
        }.use { ui ->
            // 1. Switch grid 3x3 -> 4x4
            ui.click("4×4")
            assertEquals(QuickPanelGrid.GRID_4X4, QuickPanelStore.find(context, preset.id)?.grid)

            // 2. Switch position LowerCenter -> Center
            ui.click("居中")
            assertEquals(QuickPanelPosition.Center, QuickPanelStore.find(context, preset.id)?.position)

            // 3. Click cell #1, bind one-tap command, and save
            ui.click("配置格子 1")
            ui.click("一键手电筒", dialog = true)
            ui.click("保存", dialog = true)

            val saved = requireNotNull(QuickPanelStore.find(context, preset.id))
            assertEquals(oneTap.id, saved.visibleSlots()[0].cmdId)
            assertTrue(saved.behavior.closeOnAction)

            // 4. Delete preset with confirmation
            ui.click("删除此预设")
            ui.click("确认删除", dialog = true)
            assertEquals(SettingsPage.QuickPanels, state.settingsPage)
            assertTrue(QuickPanelStore.load(context).isEmpty())
            assertFalse(QuickPanelStore.find(context, preset.id) != null)
        }
    }
}
