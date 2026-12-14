package com.flowglass.demo.system.quicktile

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuickTileStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        QuickTileStore.clearForTest(context)
    }

    @Test
    fun defaultsHaveNineSlotsWithFirstThreeEnabledAndRestDisabled() {
        val all = QuickTileStore.loadAll(context)
        assertEquals(9, all.size)
        assertEquals((1..9).toList(), all.map { it.slot })
        assertEquals(listOf(1, 2, 3), all.filter { it.enabled }.map { it.slot })
        assertEquals(listOf(4, 5, 6, 7, 8, 9), all.filterNot { it.enabled }.map { it.slot })
    }

    @Test
    fun migratesLegacySharedPreferencesWithoutLosingBindings() {
        context.getSharedPreferences("flowglass_quick_tile_slots", Context.MODE_PRIVATE)
            .edit()
            .putLong("slot_2_cmd", 77L)
            .putString("slot_2_label", "夜间模式")
            .putString("slot_2_var", "night_on")
            .commit()

        val all = QuickTileStore.loadAll(context)
        val slot2 = all.first { it.slot == 2 }
        assertTrue(slot2.enabled)
        assertEquals(77L, slot2.cmdId)
        assertEquals("夜间模式", slot2.label)
        assertEquals("night_on", slot2.stateVar)
        assertTrue("Migration persists quick_tiles.json", QuickTileStore.fileOf(context).exists())
    }

    @Test
    fun upsertSanitizesAndPersistsAllFieldsAcrossNineSlots() {
        val saved = QuickTileStore.upsert(
            context,
            QuickTileSlotConfig(
                slot = 9,
                enabled = true,
                cmdId = 99L,
                label = "  超级长的自定义磁贴名称超出了十八个字符限制  ",
                subtitle = "  副标题信息  ",
                iconId = "tabler:bolt",
                stateVar = "  flash_on  ",
                toggleStateVarOnClick = true,
            ),
        )
        assertEquals(9, saved.slot)
        assertTrue(saved.enabled)
        assertEquals(18, saved.label.length)
        assertEquals("副标题信息", saved.subtitle)
        assertEquals("tabler:bolt", saved.iconId)
        assertEquals("flash_on", saved.stateVar)
        assertTrue(saved.toggleStateVarOnClick)

        val reloaded = QuickTileStore.read(context, 9)
        assertEquals(saved, reloaded)
    }

    @Test
    fun renameStateVarUpdatesEveryBoundSlotAndReturnsChangedIds() {
        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 1, stateVar = "night_mode"))
        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 5, enabled = true, stateVar = "night_mode"))
        QuickTileStore.upsert(context, QuickTileSlotConfig(slot = 2, stateVar = "other_var"))

        val changed = QuickTileStore.renameStateVar(context, "night_mode", "dark_flag")
        assertEquals(listOf(1, 5), changed)
        assertEquals("dark_flag", QuickTileStore.read(context, 1).stateVar)
        assertEquals("dark_flag", QuickTileStore.read(context, 5).stateVar)
        assertEquals("other_var", QuickTileStore.read(context, 2).stateVar)
    }

    @Test
    fun resetSlotRestoresDefaultEnabledFlagAndClearsCustomization() {
        QuickTileStore.upsert(
            context,
            QuickTileSlotConfig(slot = 6, enabled = true, cmdId = 12L, label = "自定义"),
        )
        val reset = QuickTileStore.resetSlot(context, 6)
        assertFalse(reset.enabled)
        assertEquals(0L, reset.cmdId)
        assertEquals("", reset.label)
        assertNull(reset.iconId)
    }

    @Test
    fun backupCodecStripsDeviceLocalAddedFlagWhilePreservingSlotConfig() {
        QuickTileStore.upsert(
            context,
            QuickTileSlotConfig(
                slot = 4,
                enabled = true,
                added = true,
                cmdId = 55L,
                label = "勿扰",
                subtitle = "一键切换",
                iconId = "lucide:moon",
                stateVar = "dnd_on",
                toggleStateVarOnClick = true,
            ),
        )
        val encoded = QuickTileStore.encodeForBackup(QuickTileStore.loadAll(context))
        val decoded = QuickTileStore.decodeFromBackup(encoded)
        assertNotNull(decoded)
        val slot4 = decoded!!.first { it.slot == 4 }
        assertTrue(slot4.enabled)
        assertFalse("Device-local added state must not transfer across devices", slot4.added)
        assertEquals(55L, slot4.cmdId)
        assertEquals("勿扰", slot4.label)
        assertEquals("一键切换", slot4.subtitle)
        assertEquals("lucide:moon", slot4.iconId)
        assertEquals("dnd_on", slot4.stateVar)
        assertTrue(slot4.toggleStateVarOnClick)
    }
}
