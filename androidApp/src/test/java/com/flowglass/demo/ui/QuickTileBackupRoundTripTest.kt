package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.quicktile.QuickTileCoordinator
import com.flowglass.demo.system.quicktile.QuickTileRegistry
import com.flowglass.demo.system.quicktile.QuickTileSlotConfig
import com.flowglass.demo.system.quicktile.QuickTileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuickTileBackupRoundTripTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        QuickTileStore.clearForTest(context)
    }

    @Test
    fun backupRoundTripsAllNineQuickTileSlotsWithoutRestoringPrivilegedBackgroundSettings() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.rename(oneTap.id, "一键勿扰")

        QuickTileCoordinator.saveSlot(
            context,
            QuickTileSlotConfig(
                slot = 7,
                enabled = true,
                cmdId = oneTap.id,
                label = "会议勿扰",
                subtitle = "静音+免打扰",
                iconId = "lucide:bell-off",
                stateVar = "meeting_mode",
                toggleStateVarOnClick = true,
            ),
        )
        SystemHookSettings.setEnabled(context, true)

        val exportedSettings = readBackupAppSettings(context)
        assertTrue(exportedSettings.containsKey("quick_tiles.v1"))

        val json = exportBackupJson(state, ThemeMode.DARK, exportedSettings)

        // Wipe local slots and reset hook before simulating restore.
        QuickTileStore.clearForTest(context)
        QuickTileRegistry.setSlotEnabled(context, 7, false)
        SystemHookSettings.setEnabled(context, false)

        val parsed = parseImport(json, state)
        val restoredSettings = requireNotNull(parsed.settings).appSettings
        applyBackupAppSettings(context, restoredSettings, includeBackground = false)

        val restoredSlot7 = QuickTileStore.read(context, 7)
        assertTrue(restoredSlot7.enabled)
        assertEquals(oneTap.id, restoredSlot7.cmdId)
        assertEquals("会议勿扰", restoredSlot7.label)
        assertEquals("静音+免打扰", restoredSlot7.subtitle)
        assertEquals("lucide:bell-off", restoredSlot7.iconId)
        assertEquals("meeting_mode", restoredSlot7.stateVar)
        assertTrue(restoredSlot7.toggleStateVarOnClick)
        val cn7 = requireNotNull(QuickTileRegistry.componentNameOf(context, 7))
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            context.packageManager.getComponentEnabledSetting(cn7),
        )
        assertFalse(
            "STO-01: 恢复备份不得自动开启系统钩子后台开关",
            SystemHookSettings.isEnabled(context),
        )
    }

    @Test
    fun backupRoundTripsQuickPanelsWithoutRestoringPrivilegedBackgroundSettings() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.rename(oneTap.id, "一键锁屏")

        val preset = com.flowglass.demo.system.quickpanel.QuickPanelPreset(
            id = "qp_backup",
            name = "夜间面板",
            grid = com.flowglass.demo.system.quickpanel.QuickPanelGrid.GRID_4X4,
            position = com.flowglass.demo.system.quickpanel.QuickPanelPosition(0.45f, 0.80f),
            slots = listOf(com.flowglass.demo.system.quickpanel.QuickPanelSlot(index = 3, cmdId = oneTap.id, label = "锁屏")),
        )
        com.flowglass.demo.system.quickpanel.QuickPanelStore.save(context, listOf(preset))
        SystemHookSettings.setEnabled(context, true)

        val exportedSettings = readBackupAppSettings(context)
        assertTrue(exportedSettings.containsKey("quick_panels.v1"))
        val json = exportBackupJson(state, ThemeMode.DARK, exportedSettings)

        com.flowglass.demo.system.quickpanel.QuickPanelStore.save(context, emptyList())
        SystemHookSettings.setEnabled(context, false)

        val parsed = parseImport(json, state)
        applyBackupAppSettings(context, requireNotNull(parsed.settings).appSettings, includeBackground = false)

        val restoredPanels = com.flowglass.demo.system.quickpanel.QuickPanelStore.load(context)
        assertEquals(1, restoredPanels.size)
        assertEquals("夜间面板", restoredPanels.single().name)
        assertEquals(com.flowglass.demo.system.quickpanel.QuickPanelGrid.GRID_4X4, restoredPanels.single().grid)
        assertEquals(oneTap.id, restoredPanels.single().visibleSlots()[3].cmdId)
        assertEquals("锁屏", restoredPanels.single().visibleSlots()[3].label)
        assertFalse("STO-01: 恢复备份不得自动开启系统钩子后台开关", SystemHookSettings.isEnabled(context))

        com.flowglass.demo.system.quickpanel.QuickPanelStore.save(context, emptyList())
    }
}
