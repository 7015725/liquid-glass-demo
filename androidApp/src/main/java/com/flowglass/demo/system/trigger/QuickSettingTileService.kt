package com.flowglass.demo.system.trigger

import android.service.quicksettings.TileService
import com.flowglass.demo.system.quicktile.QuickTileCoordinator

/**
 * Base class for user-owned Quick Settings tile slots (1..9).
 * Never reads or mutates any other application's tiles.
 */
abstract class BaseQuickTileService(private val slot: Int) : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        QuickTileCoordinator.onTileAdded(this, slot)
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
        QuickTileCoordinator.onTileRemoved(this, slot)
    }

    override fun onStartListening() {
        super.onStartListening()
        QuickTileCoordinator.refreshTileAsync(this, slot, qsTile)
    }

    override fun onClick() {
        super.onClick()
        QuickTileCoordinator.handleClick(this, slot, qsTile)
    }
}

/** Slot 1 tile (preserves the original component name for existing user setups). */
class QuickSettingTileService : BaseQuickTileService(slot = 1)

/** Slot 2 tile. */
class QuickSettingTileSlot2Service : BaseQuickTileService(slot = 2)

/** Slot 3 tile. */
class QuickSettingTileSlot3Service : BaseQuickTileService(slot = 3)

/** Slot 4 tile (disabled by default in manifest until enabled in-app). */
class QuickSettingTileSlot4Service : BaseQuickTileService(slot = 4)

/** Slot 5 tile (disabled by default in manifest until enabled in-app). */
class QuickSettingTileSlot5Service : BaseQuickTileService(slot = 5)

/** Slot 6 tile (disabled by default in manifest until enabled in-app). */
class QuickSettingTileSlot6Service : BaseQuickTileService(slot = 6)

/** Slot 7 tile (disabled by default in manifest until enabled in-app). */
class QuickSettingTileSlot7Service : BaseQuickTileService(slot = 7)

/** Slot 8 tile (disabled by default in manifest until enabled in-app). */
class QuickSettingTileSlot8Service : BaseQuickTileService(slot = 8)

/** Slot 9 tile (disabled by default in manifest until enabled in-app). */
class QuickSettingTileSlot9Service : BaseQuickTileService(slot = 9)
