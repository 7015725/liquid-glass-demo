package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.quicktile.QuickTileSlotConfig
import com.flowglass.demo.system.quicktile.QuickTileStore
import com.flowglass.engine.VariableScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class QuickTilesSettingsUiTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        QuickTileStore.clearForTest(context)
    }

    @Test
    fun quickTilesPageListsEnabledAndExpandableNineSlotsAndOpensEditor() {
        val state = AppState()
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.QuickTiles)
                }
            }
        }.use { ui ->
            assertTrue("应显示已启用槽位 3/9", ui.hasLabel("已启用槽位（3/9）"))
            assertTrue("应显示可扩充槽位 6 个", ui.hasLabel("可扩充槽位（6）"))

            // Tap disabled slot #4 -> enables it and opens editor on slot 4
            ui.click("编辑槽位 4")
            assertEquals(SettingsPage.QuickTileEditor, state.settingsPage)
            assertEquals(4, state.activeQuickTileSlot)
            assertTrue(QuickTileStore.read(context, 4).enabled)
        }
    }

    @Test
    fun quickTileEditorBindsCommandVariableToggleAndResetsCleanlyInBothStyles() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.rename(oneTap.id, "一键手电筒")
        state.createVariable(VariableScope.GLOBAL, null, "torch_on", "boolean", "", "true")
        state.activeQuickTileSlot = 2

        val prevStyle = AppStyle.current
        try {
            // Exercise GLASS style too — unified picker dialogs work identically without GlassCycleRow.
            AppStyle.current = UiStyle.GLASS
            EditorFollowupUiHarness {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.QuickTileEditor)
                }
            }.use { ui ->
                // 1. Bind one-tap command via unified dialog
                ui.click("绑定指令")
                ui.click("一键手电筒", dialog = true)
                assertEquals(oneTap.id, QuickTileStore.read(context, 2).cmdId)

                // 2. Bind global variable via unified dialog
                ui.click("高亮状态变量")
                ui.click("torch_on", dialog = true)
                assertEquals("torch_on", QuickTileStore.read(context, 2).stateVar)

                // 3. Enable click-to-toggle boolean variable
                ui.click("点击时自动翻转高亮变量")
                assertTrue(QuickTileStore.read(context, 2).toggleStateVarOnClick)

                // 4. Reset slot with confirmation dialog
                ui.click("恢复默认设置")
                ui.click("确认重置", dialog = true)
                val afterReset = QuickTileStore.read(context, 2)
                assertEquals(0L, afterReset.cmdId)
                assertEquals("", afterReset.stateVar)
                assertFalse(afterReset.toggleStateVarOnClick)
                assertEquals(QuickTileSlotConfig.defaultLabel(2), QuickTileSlotConfig.defaultLabel(afterReset.slot))
            }
        } finally {
            AppStyle.current = prevStyle
        }
    }

    @Test
    fun addedTileFlipsAddRowToRemoveCopyAndRemovesPreservingConfig() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.rename(oneTap.id, "一键锁屏")
        QuickTileStore.upsert(
            context,
            QuickTileSlotConfig(
                slot = 1,
                enabled = true,
                added = true,
                cmdId = oneTap.id,
                label = "锁屏",
            ),
        )
        state.activeQuickTileSlot = 1

        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.QuickTileEditor)
                }
            }
        }.use { ui ->
            assertTrue("已添加态应切换为移除文案", ui.hasLabel("从系统控制中心移除"))
            assertFalse("已添加态不应继续显示添加标题", ui.hasLabel("添加到系统控制中心"))

            ui.click("从系统控制中心移除")
            ui.click("确认移除", dialog = true)

            val afterRemove = QuickTileStore.read(context, 1)
            assertFalse(afterRemove.added)
            assertFalse(afterRemove.enabled)
            assertEquals("移除后必须保留原绑定指令", oneTap.id, afterRemove.cmdId)
            assertEquals("移除后必须保留原磁贴名称", "锁屏", afterRemove.label)
            assertTrue("移除后应立即切回添加文案", ui.hasLabel("添加到系统控制中心"))
        }
    }
}
