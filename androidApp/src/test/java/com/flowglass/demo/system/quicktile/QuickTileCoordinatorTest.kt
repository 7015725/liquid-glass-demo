package com.flowglass.demo.system.quicktile

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.snapshot
import com.flowglass.engine.VariableScope
import kotlinx.serialization.json.JsonPrimitive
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
class QuickTileCoordinatorTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        QuickTileStore.clearForTest(context)
        QuickTileCoordinator.clearSignaturesForTest()
        AppRuntime.of(context).resetForTest()
    }

    @Test
    fun saveSlotEnablesComponentAndResetDisablesHigherSlots() {
        QuickTileCoordinator.saveSlot(
            context,
            QuickTileSlotConfig(slot = 8, enabled = true, label = "录屏"),
        )
        val cn8 = requireNotNull(QuickTileRegistry.componentNameOf(context, 8))
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            context.packageManager.getComponentEnabledSetting(cn8),
        )
        assertEquals("录屏", QuickTileStore.read(context, 8).label)

        QuickTileCoordinator.resetSlot(context, 8)
        assertFalse(QuickTileStore.read(context, 8).enabled)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            context.packageManager.getComponentEnabledSetting(cn8),
        )
    }

    @Test
    fun renamingGlobalVariableInAppStateUpdatesBoundQuickTileSlotsAutomatically() {
        val state = AppRuntime.of(context).load()
        state.createVariable(VariableScope.GLOBAL, null, "night_flag", "boolean", "", "true")
        QuickTileCoordinator.saveSlot(
            context,
            QuickTileSlotConfig(slot = 2, enabled = true, stateVar = "night_flag", toggleStateVarOnClick = true),
        )

        assertTrue(state.renameVariable(null, "night_flag", "sleep_mode", VariableScope.GLOBAL))
        assertEquals("sleep_mode", QuickTileStore.read(context, 2).stateVar)
        assertTrue(QuickTileStore.read(context, 2).toggleStateVarOnClick)
    }

    @Test
    fun snapshotSyncDoesNotThrowWhenGlobalsOrCommandsChange() {
        val state = AppRuntime.of(context).load()
        state.engineGlobals = mapOf("flash_on" to JsonPrimitive(false))
        QuickTileCoordinator.saveSlot(
            context,
            QuickTileSlotConfig(slot = 1, enabled = true, stateVar = "flash_on"),
        )
        QuickTileCoordinator.onSnapshotSaved(context, state.snapshot())
        state.engineGlobals = mapOf("flash_on" to JsonPrimitive(true))
        QuickTileCoordinator.onSnapshotSaved(context, state.snapshot())
        assertTrue(QuickTileVisualResolver.isTruthy(state.engineGlobals["flash_on"]))
    }

    @Test
    fun tileAddedAndRemoveFromControlCenterPreservesUserConfigAndUpdatesComponent() {
        QuickTileCoordinator.saveSlot(
            context,
            QuickTileSlotConfig(
                slot = 1,
                enabled = true,
                cmdId = 88L,
                label = "指纹验证",
                iconId = "tabler:fingerprint",
                stateVar = "auth_on",
            ),
        )
        QuickTileCoordinator.onTileAdded(context, 1)
        assertTrue(QuickTileStore.read(context, 1).added)

        val removed = QuickTileCoordinator.removeFromControlCenter(context, 1)
        assertFalse(removed.added)
        assertFalse(removed.enabled)
        assertEquals(88L, removed.cmdId)
        assertEquals("指纹验证", removed.label)
        assertEquals("tabler:fingerprint", removed.iconId)
        assertEquals("auth_on", removed.stateVar)
        val cn1 = requireNotNull(QuickTileRegistry.componentNameOf(context, 1))
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            context.packageManager.getComponentEnabledSetting(cn1),
        )

        // Manual system removal keeps enabled flag intact while clearing added state.
        QuickTileCoordinator.onTileAdded(context, 2)
        assertTrue(QuickTileStore.read(context, 2).added)
        QuickTileCoordinator.onTileRemoved(context, 2)
        assertFalse(QuickTileStore.read(context, 2).added)
        assertTrue(QuickTileStore.read(context, 2).enabled)
    }
}
