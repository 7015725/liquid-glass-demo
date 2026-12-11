package com.flowglass.demo.system.trigger

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService

internal data class QuickTileSlotConfig(
    val slot: Int,
    /** Bound command ID, or 0L to emit the generic QUICK_SETTING trigger event. */
    val cmdId: Long = 0L,
    /** Optional custom tile label; falls back to command title or default slot label. */
    val label: String = "",
    /** Optional global variable name whose truthiness drives Tile.STATE_ACTIVE / STATE_INACTIVE. */
    val stateVar: String = "",
)

/**
 * Stores user-configured bindings for the 3 Quick Settings tile slots.
 * Slot 1 defaults to emitting the legacy QUICK_SETTING trigger event when unbound.
 */
internal object QuickTileSlots {
    private const val PREFS = "flowglass_quick_tile_slots"
    val SLOTS = listOf(1, 2, 3)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun read(context: Context, slot: Int): QuickTileSlotConfig {
        val p = prefs(context)
        return QuickTileSlotConfig(
            slot = slot,
            cmdId = p.getLong("slot_${slot}_cmd", 0L),
            label = p.getString("slot_${slot}_label", "") ?: "",
            stateVar = p.getString("slot_${slot}_var", "") ?: "",
        )
    }

    fun readAll(context: Context): List<QuickTileSlotConfig> = SLOTS.map { read(context, it) }

    fun write(context: Context, config: QuickTileSlotConfig) {
        prefs(context).edit()
            .putLong("slot_${config.slot}_cmd", config.cmdId)
            .putString("slot_${config.slot}_label", config.label.trim())
            .putString("slot_${config.slot}_var", config.stateVar.trim())
            .apply()
        requestListening(context, config.slot)
    }

    fun requestListening(context: Context, slot: Int) {
        val serviceClass = when (slot) {
            1 -> QuickSettingTileService::class.java
            2 -> QuickSettingTileSlot2Service::class.java
            3 -> QuickSettingTileSlot3Service::class.java
            else -> return
        }
        runCatching {
            TileService.requestListeningState(
                context.applicationContext,
                ComponentName(context.applicationContext, serviceClass),
            )
        }
    }

    fun defaultLabel(slot: Int): String = if (slot == 1) "流光" else "流光 $slot"
}
