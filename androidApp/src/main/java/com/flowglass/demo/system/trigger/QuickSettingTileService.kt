package com.flowglass.demo.system.trigger

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.flowglass.demo.system.QuickCommandRunner
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Base class for user-owned Quick Settings tile slots (1..3).
 * Never reads or mutates any other application's tiles.
 */
abstract class BaseQuickTileService(private val slot: Int) : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val config = QuickTileSlots.read(this, slot)
        if (config.cmdId > 0L) {
            QuickCommandRunner.runById(this, config.cmdId, reason = "快捷磁贴 #$slot")
        } else {
            val event = TriggerEvent(
                kind = TriggerKinds.QUICK_SETTING,
                source = TriggerSource.TILE,
                atEpochMs = System.currentTimeMillis(),
            )
            if (!TriggerService.deliverIfRunning(event)) {
                TriggerService.start(this, TriggerService.ACTION_TILE)
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val config = QuickTileSlots.read(this, slot)
        val loadedState = AppRuntime.of(this).state
        val boundCmd = if (config.cmdId > 0L) loadedState?.find(config.cmdId) else null
        tile.label = when {
            config.label.isNotBlank() -> config.label
            boundCmd != null -> boundCmd.title.take(18)
            else -> QuickTileSlots.defaultLabel(slot)
        }
        val active = if (config.stateVar.isNotBlank() && loadedState != null) {
            val raw = loadedState.engineGlobals[config.stateVar] as? JsonPrimitive
            when {
                raw == null -> false
                raw.booleanOrNull != null -> raw.booleanOrNull == true
                else -> raw.content.equals("true", ignoreCase = true) || raw.content == "1"
            }
        } else {
            false
        }
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}

/** Slot 1 tile (preserves the original component name for existing user setups). */
class QuickSettingTileService : BaseQuickTileService(slot = 1)

/** Slot 2 tile. */
class QuickSettingTileSlot2Service : BaseQuickTileService(slot = 2)

/** Slot 3 tile. */
class QuickSettingTileSlot3Service : BaseQuickTileService(slot = 3)
