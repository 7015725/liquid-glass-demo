package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.quickpanel.QuickPanelGrid
import com.flowglass.demo.system.quickpanel.QuickPanelPosition
import com.flowglass.demo.system.quickpanel.QuickPanelPreset
import com.flowglass.demo.system.quickpanel.QuickPanelSlot
import com.flowglass.demo.system.quickpanel.QuickPanelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuickPanelBackupRoundTripTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun backupRoundTripsQuickPanelsWithoutRestoringPrivilegedBackgroundSettings() {
        val state = AppState()
        val oneTap = state.create(auto = false)
        state.rename(oneTap.id, "一键锁屏")

        val preset = QuickPanelPreset(
            id = "qp_backup",
            name = "夜间面板",
            grid = QuickPanelGrid.GRID_4X4,
            position = QuickPanelPosition(0.45f, 0.80f),
            slots = listOf(QuickPanelSlot(index = 3, cmdId = oneTap.id, label = "锁屏")),
        )
        QuickPanelStore.save(context, listOf(preset))
        SystemHookSettings.setEnabled(context, true)

        val exportedSettings = readBackupAppSettings(context)
        assertTrue(exportedSettings.containsKey("quick_panels.v1"))

        val json = exportBackupJson(state, ThemeMode.DARK, exportedSettings)

        // Wipe local panels and turn off hook before simulating restore.
        QuickPanelStore.save(context, emptyList())
        SystemHookSettings.setEnabled(context, false)

        val parsed = parseImport(json, state)
        val restoredSettings = requireNotNull(parsed.settings).appSettings
        applyBackupAppSettings(context, restoredSettings, includeBackground = false)

        val restoredPanels = QuickPanelStore.load(context)
        assertEquals(1, restoredPanels.size)
        assertEquals("夜间面板", restoredPanels.single().name)
        assertEquals(QuickPanelGrid.GRID_4X4, restoredPanels.single().grid)
        assertEquals(oneTap.id, restoredPanels.single().visibleSlots()[3].cmdId)
        assertEquals("锁屏", restoredPanels.single().visibleSlots()[3].label)
        assertFalse(
            "STO-01: 恢复备份不得自动开启系统钩子后台开关",
            SystemHookSettings.isEnabled(context),
        )

        QuickPanelStore.save(context, emptyList())
    }
}
