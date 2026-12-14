package com.flowglass.demo.system.quicktile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Atomic JSON store for the 9 Quick Settings tile slots (`files/quick_tiles.json`).
 *
 * Automatically migrates legacy 3-slot SharedPreferences (`flowglass_quick_tile_slots`) on first
 * read without losing any user binding, label, or state variable.
 */
internal object QuickTileStore {
    private const val FILE_NAME = "quick_tiles.json"
    private const val LEGACY_PREFS = "flowglass_quick_tile_slots"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
    private val lock = Any()
    private val _revision = MutableStateFlow(0)
    /** Monotonic revision emitted on every persistence update so open Compose pages refresh immediately. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    @Volatile private var cached: List<QuickTileSlotConfig>? = null

    private fun bumpRevision() {
        _revision.value = _revision.value + 1
    }

    fun fileOf(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    fun loadAll(context: Context): List<QuickTileSlotConfig> = synchronized(lock) {
        val file = fileOf(context)
        val rawList: List<QuickTileSlotConfig> = if (file.exists()) {
            runCatching {
                json.decodeFromString<QuickTileStorageDocument>(file.readText()).slots
            }.getOrNull().orEmpty()
        } else {
            migrateLegacyPrefsIfPresent(context).also { migrated ->
                if (migrated.any { it.isCustomized }) {
                    writeLocked(file, normalizeAll(migrated))
                }
            }
        }
        normalizeAll(rawList).also { cached = it }
    }

    fun read(context: Context, slot: Int): QuickTileSlotConfig {
        val target = slot.coerceIn(QuickTileSlotConfig.MIN_SLOT, QuickTileSlotConfig.MAX_SLOT)
        return loadAll(context).firstOrNull { it.slot == target }
            ?: QuickTileSlotConfig.defaultFor(target)
    }

    fun cachedTitle(slot: Int): String? {
        val config = cached?.firstOrNull { it.slot == slot } ?: return null
        return config.label.ifBlank { null }
    }

    fun upsert(context: Context, config: QuickTileSlotConfig): QuickTileSlotConfig {
        val clean = config.sanitized()
        val updated = synchronized(lock) {
            val current = loadAll(context).toMutableList()
            val idx = current.indexOfFirst { it.slot == clean.slot }
            if (idx >= 0) current[idx] = clean else current += clean
            val normalized = normalizeAll(current)
            writeLocked(fileOf(context), normalized)
            cached = normalized
            clean
        }
        bumpRevision()
        return updated
    }

    fun saveAll(context: Context, slots: List<QuickTileSlotConfig>) {
        val normalized = normalizeAll(slots)
        synchronized(lock) {
            writeLocked(fileOf(context), normalized)
            cached = normalized
        }
        bumpRevision()
    }

    fun resetSlot(context: Context, slot: Int): QuickTileSlotConfig =
        upsert(context, QuickTileSlotConfig.defaultFor(slot))

    /** Updates the device-local Control Center presence flag if it actually changed. */
    fun setAdded(context: Context, slot: Int, added: Boolean, forceEnableWhenAdded: Boolean = false): Boolean {
        val target = slot.coerceIn(QuickTileSlotConfig.MIN_SLOT, QuickTileSlotConfig.MAX_SLOT)
        val changed = synchronized(lock) {
            val current = loadAll(context).toMutableList()
            val idx = current.indexOfFirst { it.slot == target }
            if (idx < 0) return@synchronized false
            val old = current[idx]
            val nextEnabled = if (added && forceEnableWhenAdded) true else old.enabled
            val next = old.copy(enabled = nextEnabled, added = added && nextEnabled).sanitized()
            if (next == old) return@synchronized false
            current[idx] = next
            val normalized = normalizeAll(current)
            writeLocked(fileOf(context), normalized)
            cached = normalized
            true
        }
        if (changed) bumpRevision()
        return changed
    }

    /** Updates any tile slot bound to [oldName] when a global variable is renamed. */
    fun renameStateVar(context: Context, oldName: String, newName: String): List<Int> {
        if (oldName.isBlank() || newName.isBlank() || oldName == newName) return emptyList()
        val changed = synchronized(lock) {
            val current = loadAll(context)
            val changedSlots = mutableListOf<Int>()
            val next = current.map { slot ->
                if (slot.stateVar == oldName) {
                    changedSlots += slot.slot
                    slot.copy(stateVar = newName)
                } else {
                    slot
                }
            }
            if (changedSlots.isNotEmpty()) {
                writeLocked(fileOf(context), next)
                cached = next
            }
            changedSlots
        }
        if (changed.isNotEmpty()) bumpRevision()
        return changed
    }

    fun encodeForBackup(slots: List<QuickTileSlotConfig>): String =
        json.encodeToString(
            QuickTileStorageDocument(slots = normalizeAll(slots).map { it.copy(added = false) }),
        )

    fun decodeFromBackup(raw: String): List<QuickTileSlotConfig>? = runCatching {
        normalizeAll(json.decodeFromString<QuickTileStorageDocument>(raw).slots.map { it.copy(added = false) })
    }.getOrNull()

    /** Test helper to clear the in-memory cache and disk file cleanly. */
    internal fun clearForTest(context: Context) {
        synchronized(lock) {
            cached = null
            runCatching { fileOf(context).delete() }
            context.applicationContext
                .getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
        bumpRevision()
    }

    private fun normalizeAll(raw: List<QuickTileSlotConfig>): List<QuickTileSlotConfig> {
        val bySlot = LinkedHashMap<Int, QuickTileSlotConfig>()
        for (item in raw) {
            val clean = item.sanitized()
            bySlot[clean.slot] = clean
        }
        return QuickTileSlotConfig.ALL_SLOTS.map { slot ->
            bySlot[slot] ?: QuickTileSlotConfig.defaultFor(slot)
        }
    }

    private fun migrateLegacyPrefsIfPresent(context: Context): List<QuickTileSlotConfig> {
        val p = context.applicationContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val migrated = mutableListOf<QuickTileSlotConfig>()
        for (slot in 1..3) {
            val cmdId = p.getLong("slot_${slot}_cmd", 0L)
            val label = p.getString("slot_${slot}_label", "") ?: ""
            val stateVar = p.getString("slot_${slot}_var", "") ?: ""
            if (cmdId > 0L || label.isNotBlank() || stateVar.isNotBlank()) {
                migrated += QuickTileSlotConfig(
                    slot = slot,
                    enabled = true,
                    cmdId = cmdId,
                    label = label,
                    stateVar = stateVar,
                )
            }
        }
        return migrated
    }

    private fun writeLocked(file: File, slots: List<QuickTileSlotConfig>) {
        file.parentFile?.mkdirs()
        val payload = json.encodeToString(QuickTileStorageDocument(slots = slots))
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(payload)
        if (!tmp.renameTo(file)) {
            file.writeText(payload)
            runCatching { tmp.delete() }
        }
    }
}
