package com.flowglass.demo.system.quickpanel

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Atomic JSON store for Quick Panel presets (`files/quick_panels.json`).
 * Kept separate from `commands.json` so `RuleDocument`'s strict schema remains untouched.
 */
internal object QuickPanelStore {
    private const val FILE_NAME = "quick_panels.json"
    private const val MAX_BACKUP_CHARS = 500_000

    private val lock = Any()
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        prettyPrint = true
    }
    private val compactJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Volatile
    private var nameCache: Map<String, String> = emptyMap()

    fun fileFor(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    fun load(context: Context): List<QuickPanelPreset> = load(fileFor(context))

    fun load(file: File): List<QuickPanelPreset> = synchronized(lock) {
        if (!file.exists()) {
            nameCache = emptyMap()
            return emptyList()
        }
        val decoded = runCatching {
            val raw = file.readText(Charsets.UTF_8)
            json.decodeFromString(QuickPanelDocument.serializer(), raw)
        }.getOrNull() ?: return emptyList()
        val clean = sanitizeList(decoded.panels)
        nameCache = clean.associate { it.id to it.name }
        clean
    }

    fun find(context: Context, id: String): QuickPanelPreset? = find(fileFor(context), id)

    fun find(file: File, id: String): QuickPanelPreset? {
        val key = id.trim()
        if (key.isEmpty()) return null
        return load(file).firstOrNull { it.id == key }
    }

    fun save(context: Context, panels: List<QuickPanelPreset>): List<QuickPanelPreset> =
        save(fileFor(context), panels)

    fun save(file: File, panels: List<QuickPanelPreset>): List<QuickPanelPreset> = synchronized(lock) {
        val clean = sanitizeList(panels)
        val payload = json.encodeToString(
            QuickPanelDocument.serializer(),
            QuickPanelDocument(version = QuickPanelDocument.CURRENT_VERSION, panels = clean),
        )
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(payload.toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (!tmp.renameTo(file)) {
            file.writeText(payload, Charsets.UTF_8)
            tmp.delete()
        }
        nameCache = clean.associate { it.id to it.name }
        clean
    }

    fun upsert(context: Context, preset: QuickPanelPreset): List<QuickPanelPreset> =
        upsert(fileFor(context), preset)

    fun upsert(file: File, preset: QuickPanelPreset): List<QuickPanelPreset> = synchronized(lock) {
        val clean = preset.sanitized()
        require(clean.id.isNotEmpty()) { "快捷面板 ID 不能为空" }
        val existing = load(file)
        val idx = existing.indexOfFirst { it.id == clean.id }
        val updated = if (idx >= 0) {
            existing.toMutableList().apply { set(idx, clean) }
        } else {
            existing + clean
        }
        save(file, updated)
    }

    fun delete(context: Context, id: String): List<QuickPanelPreset> = delete(fileFor(context), id)

    fun delete(file: File, id: String): List<QuickPanelPreset> = synchronized(lock) {
        val remaining = load(file).filterNot { it.id == id }
        save(file, remaining)
    }

    fun duplicate(context: Context, id: String): QuickPanelPreset? = duplicate(fileFor(context), id)

    fun duplicate(file: File, id: String): QuickPanelPreset? = synchronized(lock) {
        val existing = load(file)
        val source = existing.firstOrNull { it.id == id } ?: return null
        val usedNames = existing.map { it.name }.toSet()
        val copy = source.copy(
            id = newId(),
            name = uniqueName("${source.name} 副本", usedNames),
        ).sanitized()
        save(file, existing + copy)
        copy
    }

    fun createNew(context: Context, grid: QuickPanelGrid = QuickPanelGrid.GRID_3X3): QuickPanelPreset =
        createNew(fileFor(context), grid)

    fun createNew(file: File, grid: QuickPanelGrid = QuickPanelGrid.GRID_3X3): QuickPanelPreset = synchronized(lock) {
        val existing = load(file)
        val preset = QuickPanelPreset(
            id = newId(),
            name = uniqueName("快捷面板", existing.map { it.name }.toSet()),
            grid = grid,
            behavior = QuickPanelBehavior(widthPercent = grid.defaultWidthPercent),
        ).sanitized()
        save(file, existing + preset)
        preset
    }

    /** Zero-IO lookup used by command summaries; falls back to null before first load. */
    fun cachedName(id: String): String? = nameCache[id.trim()]

    internal fun clearCacheForTest() {
        nameCache = emptyMap()
    }

    /** Extracts a panelId from either raw text or a JSON parameter object (`{"panelId":"..."}`). */
    fun extractPanelId(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{")) {
            val parsed = runCatching {
                (compactJson.parseToJsonElement(trimmed) as? JsonObject)
                    ?.get("panelId")
                    ?.let { (it as? JsonPrimitive)?.content }
            }.getOrNull()
            if (parsed != null) return parsed.trim()
        }
        return trimmed
    }

    fun encodeForBackup(panels: List<QuickPanelPreset>): String =
        compactJson.encodeToString(
            QuickPanelDocument.serializer(),
            QuickPanelDocument(
                version = QuickPanelDocument.CURRENT_VERSION,
                panels = sanitizeList(panels),
            ),
        )

    fun decodeFromBackup(raw: String): List<QuickPanelPreset>? {
        if (raw.isBlank() || raw.length > MAX_BACKUP_CHARS) return null
        val doc = runCatching {
            compactJson.decodeFromString(QuickPanelDocument.serializer(), raw)
        }.getOrNull() ?: return null
        if (doc.version !in 1..QuickPanelDocument.CURRENT_VERSION) return null
        return sanitizeList(doc.panels)
    }

    fun newId(): String = "qp_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    internal fun uniqueName(base: String, used: Set<String>): String {
        val root = base.trim().ifBlank { "快捷面板" }
        if (root !in used) return root
        var n = 2
        while ("$root $n" in used) n++
        return "$root $n"
    }

    private fun sanitizeList(panels: List<QuickPanelPreset>): List<QuickPanelPreset> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<QuickPanelPreset>(panels.size)
        for (preset in panels) {
            val clean = preset.sanitized()
            if (clean.id.isNotEmpty() && seen.add(clean.id)) {
                result += clean
            }
        }
        return result
    }
}
