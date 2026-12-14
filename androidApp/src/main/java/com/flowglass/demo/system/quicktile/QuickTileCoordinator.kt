package com.flowglass.demo.system.quicktile

import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import com.flowglass.demo.system.QuickCommandRunner
import com.flowglass.demo.system.exec.ExecutionRuntime
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.PersistedAppState
import com.flowglass.demo.ui.snapshot
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.VariableType
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates cold-start safe tile rendering, click execution (with optional boolean state-variable
 * toggling and post-execution refresh), component enabled state sync, and reactive refreshes when
 * commands or global variables change.
 */
internal object QuickTileCoordinator {
    private val lastSlotSignature = ConcurrentHashMap<Int, String>()

    fun saveSlot(context: Context, config: QuickTileSlotConfig): QuickTileSlotConfig {
        val app = context.applicationContext
        val normalized = if (!config.enabled) config.copy(added = false) else config
        val saved = QuickTileStore.upsert(app, normalized)
        QuickTileRegistry.setSlotEnabled(app, saved.slot, saved.enabled)
        if (saved.enabled) {
            QuickTileRegistry.requestListening(app, saved.slot)
        }
        return saved
    }

    /**
     * Removes an already-added tile from the system Control Center by disabling its [TileService]
     * component while preserving every user configuration (binding, icon, label, subtitle, variable).
     */
    fun removeFromControlCenter(context: Context, slot: Int): QuickTileSlotConfig {
        val app = context.applicationContext
        val existing = QuickTileStore.read(app, slot)
        val updated = QuickTileStore.upsert(app, existing.copy(enabled = false, added = false))
        QuickTileRegistry.setSlotEnabled(app, updated.slot, enabled = false)
        lastSlotSignature.remove(updated.slot)
        return updated
    }

    fun markAdded(context: Context, slot: Int, added: Boolean) {
        val app = context.applicationContext
        QuickTileStore.setAdded(app, slot, added = added, forceEnableWhenAdded = added)
        if (added) {
            QuickTileRegistry.requestListening(app, slot)
        }
    }

    fun onTileAdded(context: Context, slot: Int) {
        val app = context.applicationContext
        QuickTileStore.setAdded(app, slot, added = true, forceEnableWhenAdded = true)
        QuickTileRegistry.requestListening(app, slot)
    }

    fun onTileRemoved(context: Context, slot: Int) {
        val app = context.applicationContext
        QuickTileStore.setAdded(app, slot, added = false)
        lastSlotSignature.remove(slot)
    }

    fun resetSlot(context: Context, slot: Int): QuickTileSlotConfig {
        val app = context.applicationContext
        val previous = QuickTileStore.read(app, slot)
        val reset = QuickTileStore.upsert(
            app,
            QuickTileSlotConfig.defaultFor(slot).copy(
                added = previous.added && QuickTileSlotConfig.defaultEnabled(slot),
            ),
        )
        QuickTileRegistry.setSlotEnabled(app, reset.slot, reset.enabled)
        if (reset.enabled) {
            QuickTileRegistry.requestListening(app, reset.slot)
        } else {
            lastSlotSignature.remove(reset.slot)
        }
        return reset
    }

    fun applyAllFromBackup(context: Context, slots: List<QuickTileSlotConfig>) {
        val app = context.applicationContext
        QuickTileStore.saveAll(app, slots)
        val normalized = QuickTileStore.loadAll(app)
        QuickTileRegistry.syncAllComponentStates(app, normalized)
        normalized.filter { it.enabled }.forEach { QuickTileRegistry.requestListening(app, it.slot) }
    }

    fun onGlobalVariableRenamed(context: Context, oldName: String, newName: String) {
        val app = context.applicationContext
        val changed = QuickTileStore.renameStateVar(app, oldName, newName)
        changed.forEach { slot -> QuickTileRegistry.requestListening(app, slot) }
    }

    /**
     * Called whenever [AppRuntime] finishes persisting a snapshot. Refreshes only enabled tiles
     * whose resolved label, subtitle, icon, or boolean state actually changed since last sync.
     */
    fun onSnapshotSaved(context: Context, snapshot: PersistedAppState) {
        val app = context.applicationContext
        val slots = QuickTileStore.loadAll(app)
        val commandsById = (snapshot.oneTaps + snapshot.autoCmds).associateBy { it.id }
        for (slot in slots) {
            if (!slot.enabled) {
                lastSlotSignature.remove(slot.slot)
                continue
            }
            val resolved = QuickTileVisualResolver.resolve(slot, commandsById, snapshot.engineGlobals)
            val sig = buildString {
                append(resolved.title).append('|')
                append(resolved.subtitle).append('|')
                append(resolved.iconId.orEmpty()).append('|')
                append(resolved.active)
            }
            val previous = lastSlotSignature.put(slot.slot, sig)
            if (previous != null && previous != sig) {
                QuickTileRegistry.requestListening(app, slot.slot)
            }
        }
    }

    /**
     * Cold-start safe tile refresh: loads [AppRuntime] asynchronously off the main thread when the
     * process was just woken by SystemUI, then applies label, API 29+ subtitle, monochrome icon,
     * and active/inactive state on the main thread.
     */
    fun refreshTileAsync(context: Context, slot: Int, tile: Tile?) {
        if (tile == null) return
        val app = context.applicationContext
        ExecutionRuntime.scope.launch {
            val config = withContext(Dispatchers.IO) {
                // SystemUI only invokes onStartListening() for tiles actually placed in Control Center.
                QuickTileStore.setAdded(app, slot, added = true, forceEnableWhenAdded = true)
                QuickTileStore.read(app, slot)
            }
            val state = AppRuntime.of(app).state ?: withContext(Dispatchers.IO) {
                AppRuntime.of(app).load()
            }
            val commandsById = withContext(Dispatchers.Main.immediate) {
                state.allCommands().associateBy { it.id }
            }
            val globals = withContext(Dispatchers.Main.immediate) { state.engineGlobals }
            val resolved = QuickTileVisualResolver.resolve(config, commandsById, globals)
            val icon = withContext(Dispatchers.Default) {
                QuickTileIconRenderer.renderIcon(app, resolved.iconId)
            }
            withContext(Dispatchers.Main.immediate) {
                applyToTile(tile, resolved, icon)
            }
        }
    }

    /**
     * Handles a tile tap from SystemUI:
     * 1. Optionally flips the configured boolean global variable and persists the change;
     * 2. Runs the bound command (refreshing the tile again once execution finishes) or dispatches
     *    the generic `QUICK_SETTING` trigger event when unbound.
     */
    fun handleClick(context: Context, slot: Int, tile: Tile?) {
        val app = context.applicationContext
        ExecutionRuntime.scope.launch {
            val config = withContext(Dispatchers.IO) { QuickTileStore.read(app, slot) }
            val runtime = AppRuntime.of(app)
            val state = runtime.state ?: withContext(Dispatchers.IO) { runtime.load() }

            if (config.toggleStateVarOnClick && config.stateVar.isNotBlank()) {
                val nextValue = withContext(Dispatchers.Main.immediate) {
                    val current = QuickTileVisualResolver.isTruthy(state.engineGlobals[config.stateVar])
                    val flipped = !current
                    val meta = state.engineGlobalMeta[config.stateVar]
                        ?: GlobalVariableMeta(type = VariableType.BOOLEAN.storageKey)
                    state.engineGlobals = state.engineGlobals + (config.stateVar to JsonPrimitive(flipped))
                    state.engineGlobalMeta = state.engineGlobalMeta + (config.stateVar to meta)
                    flipped
                }
                runtime.requestSave { state.snapshot() }
                // Apply flipped visual state immediately so SystemUI responds without waiting for IO.
                val commandsById = withContext(Dispatchers.Main.immediate) {
                    state.allCommands().associateBy { it.id }
                }
                val globals = withContext(Dispatchers.Main.immediate) { state.engineGlobals }
                val resolved = QuickTileVisualResolver.resolve(config, commandsById, globals)
                    .copy(active = nextValue)
                val icon = withContext(Dispatchers.Default) {
                    QuickTileIconRenderer.renderIcon(app, resolved.iconId)
                }
                if (tile != null) {
                    withContext(Dispatchers.Main.immediate) { applyToTile(tile, resolved, icon) }
                }
            }

            if (config.cmdId > 0L) {
                QuickCommandRunner.runById(
                    context = app,
                    cmdId = config.cmdId,
                    reason = "快捷磁贴 #$slot",
                    onComplete = { QuickTileRegistry.requestListening(app, slot) },
                )
            } else {
                val event = TriggerEvent(
                    kind = TriggerKinds.QUICK_SETTING,
                    source = TriggerSource.TILE,
                    atEpochMs = System.currentTimeMillis(),
                )
                withContext(Dispatchers.Main.immediate) {
                    if (!TriggerService.deliverIfRunning(event)) {
                        TriggerService.start(app, TriggerService.ACTION_TILE)
                    }
                }
                refreshTileAsync(app, slot, tile)
            }
        }
    }

    internal fun applyToTile(
        tile: Tile,
        resolved: QuickTileResolvedState,
        icon: android.graphics.drawable.Icon,
    ) {
        tile.label = resolved.title
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = resolved.subtitle.ifBlank { null }
        }
        tile.icon = icon
        tile.state = if (resolved.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        runCatching { tile.updateTile() }
    }

    internal fun clearSignaturesForTest() {
        lastSlotSignature.clear()
    }
}
