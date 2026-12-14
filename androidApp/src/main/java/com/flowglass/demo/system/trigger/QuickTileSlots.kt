package com.flowglass.demo.system.trigger

import android.content.Context
import com.flowglass.demo.system.quicktile.QuickTileCoordinator
import com.flowglass.demo.system.quicktile.QuickTileRegistry
import com.flowglass.demo.system.quicktile.QuickTileStore

/**
 * Compatibility alias so existing callers and tests referencing `system.trigger.QuickTileSlotConfig`
 * continue to work seamlessly while all storage and orchestration live in `system.quicktile`.
 */
internal typealias QuickTileSlotConfig = com.flowglass.demo.system.quicktile.QuickTileSlotConfig

/** Compatibility facade delegating to [QuickTileStore] and [QuickTileCoordinator]. */
internal object QuickTileSlots {
    val SLOTS: List<Int> = QuickTileSlotConfig.ALL_SLOTS

    fun read(context: Context, slot: Int): QuickTileSlotConfig =
        QuickTileStore.read(context, slot)

    fun readAll(context: Context): List<QuickTileSlotConfig> =
        QuickTileStore.loadAll(context)

    fun write(context: Context, config: QuickTileSlotConfig) {
        QuickTileCoordinator.saveSlot(context, config)
    }

    fun requestListening(context: Context, slot: Int) {
        QuickTileRegistry.requestListening(context, slot)
    }

    fun defaultLabel(slot: Int): String = QuickTileSlotConfig.defaultLabel(slot)
}
