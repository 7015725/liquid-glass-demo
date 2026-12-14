package com.flowglass.demo.system.quicktile

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.quicksettings.TileService
import com.flowglass.demo.system.trigger.BaseQuickTileService
import com.flowglass.demo.system.trigger.QuickSettingTileService
import com.flowglass.demo.system.trigger.QuickSettingTileSlot2Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot3Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot4Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot5Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot6Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot7Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot8Service
import com.flowglass.demo.system.trigger.QuickSettingTileSlot9Service

/**
 * Registry mapping slots 1..9 to their Android [TileService] component names and synchronizing
 * [PackageManager] enabled state with persisted slot preferences.
 */
internal object QuickTileRegistry {

    fun serviceClassOf(slot: Int): Class<out BaseQuickTileService>? = when (slot) {
        1 -> QuickSettingTileService::class.java
        2 -> QuickSettingTileSlot2Service::class.java
        3 -> QuickSettingTileSlot3Service::class.java
        4 -> QuickSettingTileSlot4Service::class.java
        5 -> QuickSettingTileSlot5Service::class.java
        6 -> QuickSettingTileSlot6Service::class.java
        7 -> QuickSettingTileSlot7Service::class.java
        8 -> QuickSettingTileSlot8Service::class.java
        9 -> QuickSettingTileSlot9Service::class.java
        else -> null
    }

    fun componentNameOf(context: Context, slot: Int): ComponentName? {
        val cls = serviceClassOf(slot) ?: return null
        return ComponentName(context.applicationContext, cls)
    }

    fun setSlotEnabled(context: Context, slot: Int, enabled: Boolean) {
        val app = context.applicationContext
        val cn = componentNameOf(app, slot) ?: return
        val target = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            val pm = app.packageManager
            if (pm.getComponentEnabledSetting(cn) != target) {
                pm.setComponentEnabledSetting(cn, target, PackageManager.DONT_KILL_APP)
            }
        }
    }

    fun syncAllComponentStates(context: Context, slots: List<QuickTileSlotConfig>) {
        for (slot in slots) {
            setSlotEnabled(context, slot.slot, slot.enabled)
        }
    }

    fun requestListening(context: Context, slot: Int) {
        val app = context.applicationContext
        val cn = componentNameOf(app, slot) ?: return
        runCatching {
            TileService.requestListeningState(app, cn)
        }
    }
}
