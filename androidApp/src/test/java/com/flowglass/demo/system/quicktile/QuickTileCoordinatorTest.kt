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

    @Test
    fun iconRendererRegistryAndInstallerMapCorrectly() {
        org.junit.Assert.assertNull(QuickTileIconRenderer.rasterize(emptyList(), 72))
        val bmp = QuickTileIconRenderer.rasterize(listOf("s:M13 3l0 7l6 0l-8 11l0 -7l-6 0l8 -11"), sizePx = 72)
        org.junit.Assert.assertNotNull(bmp)
        assertEquals(72, bmp!!.width)
        assertEquals(72, bmp.height)

        for (slot in 1..9) {
            org.junit.Assert.assertNotNull("Slot $slot component must exist", QuickTileRegistry.componentNameOf(context, slot))
        }
        org.junit.Assert.assertNull(QuickTileRegistry.componentNameOf(context, 0))
        org.junit.Assert.assertNull(QuickTileRegistry.componentNameOf(context, 10))
        val cn5 = requireNotNull(QuickTileRegistry.componentNameOf(context, 5))
        QuickTileRegistry.setSlotEnabled(context, 5, true)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, context.packageManager.getComponentEnabledSetting(cn5))
        QuickTileRegistry.setSlotEnabled(context, 5, false)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, context.packageManager.getComponentEnabledSetting(cn5))

        assertTrue(QuickTileInstaller.supportsOneTapAdd())
        val added = QuickTileInstaller.mapResultCode(android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED, "夜间模式")
        assertTrue(added.accepted)
        assertTrue(added.message.contains("已将「夜间模式」添加"))
        val already = QuickTileInstaller.mapResultCode(android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED, "夜间模式")
        assertTrue(already.accepted)
        assertTrue(already.message.contains("已在控制中心"))
        assertFalse(QuickTileInstaller.mapResultCode(android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED, "夜间模式").accepted)
    }

    @Test
    fun storeDefaultsMigrationUpsertRenameResetAndBackupCodec() {
        val all = QuickTileStore.loadAll(context)
        assertEquals(9, all.size)
        assertEquals((1..9).toList(), all.map { it.slot })
        assertEquals(listOf(1, 2, 3), all.filter { it.enabled }.map { it.slot })
        assertEquals(listOf(4, 5, 6, 7, 8, 9), all.filterNot { it.enabled }.map { it.slot })

        QuickTileStore.clearForTest(context)
        context.getSharedPreferences("flowglass_quick_tile_slots", Context.MODE_PRIVATE)
            .edit()
            .putLong("slot_2_cmd", 77L)
            .putString("slot_2_label", "夜间模式")
            .putString("slot_2_var", "night_on")
            .commit()
        val slot2 = QuickTileStore.loadAll(context).first { it.slot == 2 }
        assertTrue(slot2.enabled)
        assertEquals(77L, slot2.cmdId)
        assertEquals("夜间模式", slot2.label)
        assertEquals("night_on", slot2.stateVar)
        assertTrue("Migration persists quick_tiles.json", QuickTileStore.fileOf(context).exists())

        val saved = QuickTileStore.upsert(
            context,
            QuickTileSlotConfig(
                slot = 9, enabled = true, cmdId = 99L,
                label = "  超级长的自定义磁贴名称超出了十八个字符限制  ",
                subtitle = "  副标题信息  ", iconId = "tabler:bolt",
                stateVar = "  flash_on  ", toggleStateVarOnClick = true,
            ),
        )
        assertEquals(18, saved.label.length)
        assertEquals("副标题信息", saved.subtitle)
        assertEquals("flash_on", saved.stateVar)
        assertEquals(saved, QuickTileStore.read(context, 9))

        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 1, stateVar = "night_mode"))
        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 5, enabled = true, stateVar = "night_mode"))
        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 2, stateVar = "other_var"))
        assertEquals(listOf(1, 5), QuickTileStore.renameStateVar(context, "night_mode", "dark_flag"))
        assertEquals("dark_flag", QuickTileStore.read(context, 1).stateVar)
        assertEquals("dark_flag", QuickTileStore.read(context, 5).stateVar)
        assertEquals("other_var", QuickTileStore.read(context, 2).stateVar)

        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 6, enabled = true, cmdId = 12L, label = "自定义"))
        val reset = QuickTileStore.resetSlot(context, 6)
        assertFalse(reset.enabled)
        assertEquals(0L, reset.cmdId)
        assertEquals("", reset.label)
        org.junit.Assert.assertNull(reset.iconId)

        QuickTileStore.upsert(
            context,
            QuickTileSlotConfig(
                slot = 4, enabled = true, added = true, cmdId = 55L,
                label = "勿扰", subtitle = "一键切换", iconId = "lucide:moon",
                stateVar = "dnd_on", toggleStateVarOnClick = true,
            ),
        )
        val decoded = QuickTileStore.decodeFromBackup(QuickTileStore.encodeForBackup(QuickTileStore.loadAll(context)))!!
        val slot4 = decoded.first { it.slot == 4 }
        assertTrue(slot4.enabled)
        assertFalse("Device-local added state must not transfer across devices", slot4.added)
        assertEquals(55L, slot4.cmdId)
        assertEquals("勿扰", slot4.label)
        assertEquals("lucide:moon", slot4.iconId)
        assertTrue(slot4.toggleStateVarOnClick)
    }

    @Test
    fun visualResolverHandlesFallbackMissingTargetsAndDisabledSlots() {
        val cmd = com.flowglass.demo.ui.Cmd(
            id = 10L, auto = false, ic = com.flowglass.demo.ui.Ic.Tap,
            title = "开启省电模式", desc = "", actions = emptyList(), iconId = "tabler:battery",
        )
        val resolved = QuickTileVisualResolver.resolve(
            config = QuickTileSlotConfig(
                slot = 1, cmdId = 10L, label = "", subtitle = "省电开关",
                stateVar = "power_save", toggleStateVarOnClick = true,
            ),
            commandsById = mapOf(10L to cmd),
            globals = mapOf("power_save" to JsonPrimitive(true)),
        )
        assertEquals("开启省电模式", resolved.title)
        assertEquals("tabler:battery", resolved.iconId)
        assertTrue(resolved.active)
        assertFalse(resolved.missingCommand)
        assertFalse(resolved.missingStateVar)
        assertTrue(
            QuickTileVisualResolver.summaryLine(
                QuickTileSlotConfig(slot = 1, cmdId = 10L, stateVar = "power_save", toggleStateVarOnClick = true),
                resolved,
            ).contains("翻转：power_save"),
        )

        val missingConfig = QuickTileSlotConfig(slot = 2, cmdId = 999L, label = "", stateVar = "removed_flag")
        val missing = QuickTileVisualResolver.resolve(missingConfig, emptyMap(), emptyMap())
        assertTrue(missing.missingCommand)
        assertTrue(missing.missingStateVar)
        assertFalse(missing.active)
        assertEquals("流光 2", missing.title)
        val summary = QuickTileVisualResolver.summaryLine(missingConfig, missing)
        assertTrue(summary.contains("绑定指令已删除"))
        assertTrue(summary.contains("变量已删除"))

        val disabled = QuickTileVisualResolver.resolve(QuickTileSlotConfig.defaultFor(7), emptyMap(), emptyMap())
        assertFalse(disabled.enabled)
        assertEquals("流光 7", disabled.title)
        assertTrue(QuickTileVisualResolver.summaryLine(QuickTileSlotConfig.defaultFor(7), disabled).contains("未启用"))
    }
}
