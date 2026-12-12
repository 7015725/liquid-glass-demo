package com.flowglass.demo.system.clipboard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Internal payload marker; never shown as a length. An old hook only knows its retained prefix.
internal const val UNKNOWN_CLIP_ORIGINAL_LENGTH = -1

internal class ClipboardDatabase(
    context: Context,
    name: String = DB_NAME,
) : SQLiteOpenHelper(context.applicationContext, name, null, VERSION) {
    init {
        runCatching { setWriteAheadLoggingEnabled(true) }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        if (!db.isReadOnly) {
            runCatching { db.enableWriteAheadLogging() }
            runCatching { db.execSQL("PRAGMA busy_timeout = 5000") }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS clipboard_entries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                changed_at INTEGER NOT NULL,
                changed_at_text TEXT NOT NULL,
                package_name TEXT NOT NULL DEFAULT '',
                user_id INTEGER NOT NULL DEFAULT 0,
                mime_type TEXT NOT NULL DEFAULT 'text/plain',
                label TEXT NOT NULL DEFAULT '',
                content TEXT NOT NULL,
                content_length INTEGER NOT NULL DEFAULT 0,
                source TEXT NOT NULL DEFAULT 'UNKNOWN',
                content_hash TEXT NOT NULL,
                truncated INTEGER NOT NULL DEFAULT 0,
                pinned INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_clipboard_changed ON clipboard_entries(changed_at DESC, id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_clipboard_pinned_changed ON clipboard_entries(pinned DESC, changed_at DESC, id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_clipboard_hash ON clipboard_entries(content_hash)")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_clipboard_package ON clipboard_entries(package_name, changed_at DESC)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE clipboard_entries ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_clipboard_pinned_changed ON clipboard_entries(pinned DESC, changed_at DESC, id DESC)",
            )
        }
    }

    companion object {
        const val DB_NAME = "flowglass-clipboard.db"
        const val VERSION = 2
    }
}

internal class ClipboardHistoryStore(
    context: Context,
    databaseName: String = ClipboardDatabase.DB_NAME,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val database = ClipboardDatabase(context, databaseName)

    fun record(
        entry: ClipboardEntry,
        dedupeWindowMs: Long = 1_200L,
        mergeDuplicates: Boolean = false,
    ): Long? {
        val db = database.writableDatabase
        // Both reports can arrive on different IO workers. Match, enrich and insert atomically.
        db.beginTransaction()
        try {
            val id = db.recordEntry(entry, dedupeWindowMs, mergeDuplicates)
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    private fun SQLiteDatabase.recordEntry(
        entry: ClipboardEntry,
        dedupeWindowMs: Long,
        mergeDuplicates: Boolean,
    ): Long? {
        val hash = sha256(entry.content)
        val state = when {
            entry.contentLength == UNKNOWN_CLIP_ORIGINAL_LENGTH -> LENGTH_UNKNOWN
            entry.truncated -> LENGTH_TRUNCATED
            else -> LENGTH_COMPLETE
        }
        val length = if (state == LENGTH_UNKNOWN) entry.content.length else entry.contentLength
        if (dedupeWindowMs > 0) {
            val radius = dedupeWindowMs - 1
            val start = entry.changedAt.coerceAtLeast(Long.MIN_VALUE + radius) - radius
            val exact = findMatch(hash, start, entry.changedAt,
                "content_length = ? AND truncated = ?", arrayOf(length.toString(), state.toString()))
            // Only the old hook lacks the fields. Two known observations still require exact metadata.
            val legacyTwin = if (exact == null) {
                val end = entry.changedAt.coerceAtMost(Long.MAX_VALUE - radius) + radius
                findLegacyTwin(hash, start, end, state, entry)
            } else null
            val existing = exact ?: legacyTwin
            if (existing != null) {
                val updates = ContentValues().apply {
                    if (entry.packageName.isNotBlank() && existing.packageName.isBlank()) {
                        put("package_name", entry.packageName)
                        put("user_id", entry.userId)
                        if (legacyTwin == null) put("source", entry.source.name)
                    }
                    if (legacyTwin != null && state != LENGTH_UNKNOWN) {
                        put("content_length", length)
                        put("truncated", state)
                        // Preserve the source of the trusted length; keep any hook attribution above.
                        put("source", entry.source.name)
                    }
                }
                if (updates.size() > 0) update(
                    "clipboard_entries", updates, "id = ?", arrayOf(existing.id.toString()),
                )
                return null
            }
        }
        if (mergeDuplicates && state != LENGTH_UNKNOWN) {
            val merged = mergeExistingByHash(hash, length, state, entry)
            if (merged != null) return merged
        }
        val values = ContentValues().apply {
            put("changed_at", entry.changedAt)
            put("changed_at_text", entry.changedAtText.ifBlank { formatTime(entry.changedAt) })
            put("package_name", entry.packageName)
            put("user_id", entry.userId)
            put("mime_type", entry.mimeType)
            put("label", entry.label)
            put("content", entry.content)
            put("content_length", length)
            put("source", entry.source.name)
            put("content_hash", hash)
            put("truncated", state)
            put("pinned", if (entry.pinned) 1 else 0)
        }
        return insert("clipboard_entries", null, values).takeIf { it >= 0L }
    }

    private fun SQLiteDatabase.mergeExistingByHash(
        hash: String,
        length: Int,
        state: Int,
        entry: ClipboardEntry,
    ): Long? {
        val matches = rawQuery(
            "SELECT id, changed_at, package_name, pinned FROM clipboard_entries " +
                "WHERE content_hash = ? AND content_length = ? AND truncated = ? " +
                "ORDER BY pinned DESC, changed_at DESC, id DESC",
            arrayOf(hash, length.toString(), state.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        MergeCandidate(
                            id = cursor.getLong(0),
                            changedAt = cursor.getLong(1),
                            packageName = cursor.getString(2),
                            pinned = cursor.getInt(3) != 0,
                        ),
                    )
                }
            }
        }
        if (matches.isEmpty()) return null
        val keeper = matches.first()
        val anyPinned = entry.pinned || matches.any { it.pinned }
        val newestAt = maxOf(entry.changedAt, matches.maxOf { it.changedAt })
        val resolvedPkg = entry.packageName.ifBlank {
            matches.firstOrNull { it.packageName.isNotBlank() }?.packageName.orEmpty()
        }
        val updates = ContentValues().apply {
            put("changed_at", newestAt)
            if (newestAt == entry.changedAt) {
                put("changed_at_text", entry.changedAtText.ifBlank { formatTime(newestAt) })
            }
            if (resolvedPkg.isNotBlank()) {
                put("package_name", resolvedPkg)
                if (entry.packageName.isNotBlank()) put("user_id", entry.userId)
            }
            if (entry.source != ClipboardCaptureSource.UNKNOWN) {
                put("source", entry.source.name)
            }
            if (entry.label.isNotBlank()) {
                put("label", entry.label)
            }
            put("pinned", if (anyPinned) 1 else 0)
        }
        update("clipboard_entries", updates, "id = ?", arrayOf(keeper.id.toString()))
        for (extra in matches.drop(1)) {
            delete("clipboard_entries", "id = ?", arrayOf(extra.id.toString()))
        }
        return keeper.id
    }

    /**
     * Collapses pre-existing duplicate rows (same content_hash, length, and known truncation state),
     * preserving the newest timestamp, pinned flag, and non-blank source attribution.
     */
    fun deduplicateExisting(): Int {
        val db = database.writableDatabase
        var removed = 0
        db.beginTransaction()
        try {
            val groups = db.rawQuery(
                "SELECT content_hash, content_length, truncated FROM clipboard_entries " +
                    "WHERE truncated != $LENGTH_UNKNOWN " +
                    "GROUP BY content_hash, content_length, truncated HAVING COUNT(*) > 1",
                null,
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(Triple(cursor.getString(0), cursor.getInt(1), cursor.getInt(2)))
                    }
                }
            }
            for ((hash, length, state) in groups) {
                val rows = db.rawQuery(
                    "SELECT id, changed_at, changed_at_text, package_name, user_id, pinned FROM clipboard_entries " +
                        "WHERE content_hash = ? AND content_length = ? AND truncated = ? " +
                        "ORDER BY pinned DESC, changed_at DESC, id DESC",
                    arrayOf(hash, length.toString(), state.toString()),
                ).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                ExistingRow(
                                    id = cursor.getLong(0),
                                    changedAt = cursor.getLong(1),
                                    changedAtText = cursor.getString(2),
                                    packageName = cursor.getString(3),
                                    userId = cursor.getInt(4),
                                    pinned = cursor.getInt(5) != 0,
                                ),
                            )
                        }
                    }
                }
                if (rows.size <= 1) continue
                val keeper = rows.first()
                val newest = rows.maxBy { it.changedAt }
                val attributed = rows.firstOrNull { it.packageName.isNotBlank() }
                val anyPinned = rows.any { it.pinned }
                val updates = ContentValues().apply {
                    put("changed_at", newest.changedAt)
                    put("changed_at_text", newest.changedAtText)
                    if (attributed != null && keeper.packageName.isBlank()) {
                        put("package_name", attributed.packageName)
                        put("user_id", attributed.userId)
                    }
                    put("pinned", if (anyPinned) 1 else 0)
                }
                db.update("clipboard_entries", updates, "id = ?", arrayOf(keeper.id.toString()))
                for (extra in rows.drop(1)) {
                    removed += db.delete("clipboard_entries", "id = ?", arrayOf(extra.id.toString()))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return removed
    }

    private fun SQLiteDatabase.findLegacyTwin(
        hash: String,
        start: Long,
        end: Long,
        state: Int,
        entry: ClipboardEntry,
    ): Duplicate? {
        val retained = entry.content.length
        val atCap = retained == ClipboardPayloadReader.MAX_CONTENT_CHARS
        return when {
            state == LENGTH_UNKNOWN && entry.source == ClipboardCaptureSource.SYSTEM_HOOK -> {
                // The old hook could only have cut the text if it reached the existing cap.
                val truncatedPrefix = if (atCap) " OR (truncated = $LENGTH_TRUNCATED AND content_length > ?)" else ""
                val lengths = if (atCap) arrayOf(retained.toString(), retained.toString()) else arrayOf(retained.toString())
                findMatch(hash, start, end,
                    "source = ? AND ((truncated = $LENGTH_COMPLETE AND content_length = ?)$truncatedPrefix)",
                    arrayOf(ClipboardCaptureSource.FOREGROUND.name) + lengths, entry.changedAt)
            }
            entry.source == ClipboardCaptureSource.FOREGROUND &&
                (state == LENGTH_COMPLETE || state == LENGTH_TRUNCATED && atCap) ->
                findMatch(hash, start, end, "source = ? AND truncated = $LENGTH_UNKNOWN AND content_length = ?",
                    arrayOf(ClipboardCaptureSource.SYSTEM_HOOK.name, retained.toString()), entry.changedAt)
            else -> null
        }
    }

    private fun SQLiteDatabase.findMatch(
        hash: String,
        start: Long,
        end: Long,
        predicate: String,
        matchArgs: Array<String>,
        nearestTo: Long? = null,
    ): Duplicate? {
        // Legacy reports may arrive out of timestamp order. Use the nearest candidate in that window.
        val order = if (nearestTo == null) "" else "ABS(changed_at - ?), "
        val args = arrayOf(hash, start.toString(), end.toString()) + matchArgs
        return rawQuery(
            "SELECT id, package_name FROM clipboard_entries WHERE content_hash = ? " +
                "AND changed_at BETWEEN ? AND ? AND ($predicate) ORDER BY ${order}changed_at DESC, id DESC LIMIT 1",
            if (nearestTo == null) args else args + nearestTo.toString(),
        ).use { if (it.moveToFirst()) Duplicate(it.getLong(0), it.getString(1)) else null }
    }

    fun query(query: ClipboardQuery): ClipboardPage {
        val clauses = mutableListOf<String>()
        val argList = mutableListOf<String>()
        val term = query.search.trim()
        if (term.isNotEmpty()) {
            clauses += "(content LIKE ? ESCAPE '\\' OR package_name LIKE ? ESCAPE '\\' OR label LIKE ? ESCAPE '\\')"
            val escaped = term
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
            val like = "%$escaped%"
            argList += like
            argList += like
            argList += like
        }
        when (query.filter) {
            ClipboardFilter.ALL -> Unit
            ClipboardFilter.PINNED -> clauses += "pinned = 1"
            ClipboardFilter.LINKS -> clauses += "(content LIKE '%http://%' OR content LIKE '%https://%' OR content LIKE '%www.%')"
        }
        val where = if (clauses.isEmpty()) "" else " WHERE " + clauses.joinToString(" AND ")
        val args = argList.toTypedArray()
        val db = database.readableDatabase
        val total = db.rawQuery(
            "SELECT COUNT(*) FROM clipboard_entries$where",
            args,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        val pinnedCount = db.rawQuery(
            "SELECT COUNT(*) FROM clipboard_entries WHERE pinned = 1",
            null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        val rows = db.rawQuery(
            "SELECT * FROM clipboard_entries$where " +
                "ORDER BY pinned DESC, changed_at DESC, id DESC LIMIT ? OFFSET ?",
            args + arrayOf(query.limit.coerceIn(1, 500).toString(), query.offset.coerceAtLeast(0).toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toEntry())
            }
        }
        return ClipboardPage(rows, total, pinnedCount)
    }

    fun count(): Int = database.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM clipboard_entries", null,
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    fun setPinned(id: Long, pinned: Boolean): Boolean {
        val values = ContentValues().apply { put("pinned", if (pinned) 1 else 0) }
        return database.writableDatabase.update(
            "clipboard_entries", values, "id = ?", arrayOf(id.toString()),
        ) > 0
    }

    fun delete(id: Long): Int =
        database.writableDatabase.delete("clipboard_entries", "id = ?", arrayOf(id.toString()))

    fun clear(includePinned: Boolean = false) {
        if (includePinned) {
            database.writableDatabase.delete("clipboard_entries", null, null)
        } else {
            database.writableDatabase.delete("clipboard_entries", "pinned = 0", null)
        }
    }

    fun trim(now: Long = this.now(), retentionDays: Int, maxEntries: Int) {
        val db = database.writableDatabase
        val cutoff = now - retentionDays.coerceAtLeast(0).toLong() * 24L * 60L * 60L * 1_000L
        db.delete("clipboard_entries", "pinned = 0 AND changed_at < ?", arrayOf(cutoff.toString()))
        val pinnedCount = db.rawQuery(
            "SELECT COUNT(*) FROM clipboard_entries WHERE pinned = 1", null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        val unpinnedLimit = (maxEntries.coerceAtLeast(1) - pinnedCount).coerceAtLeast(0)
        db.execSQL(
            "DELETE FROM clipboard_entries WHERE pinned = 0 AND id NOT IN " +
                "(SELECT id FROM clipboard_entries WHERE pinned = 0 ORDER BY changed_at DESC, id DESC LIMIT ?)",
            arrayOf(unpinnedLimit.toString()),
        )
    }

    fun close() = database.close()

    private fun Cursor.toEntry(): ClipboardEntry = ClipboardEntry(
        id = getLong(getColumnIndexOrThrow("id")),
        changedAt = getLong(getColumnIndexOrThrow("changed_at")),
        changedAtText = getString(getColumnIndexOrThrow("changed_at_text")),
        packageName = getString(getColumnIndexOrThrow("package_name")),
        userId = getInt(getColumnIndexOrThrow("user_id")),
        mimeType = getString(getColumnIndexOrThrow("mime_type")),
        label = getString(getColumnIndexOrThrow("label")),
        content = getString(getColumnIndexOrThrow("content")),
        contentLength = getInt(getColumnIndexOrThrow("content_length")),
        source = runCatching {
            ClipboardCaptureSource.valueOf(getString(getColumnIndexOrThrow("source")))
        }.getOrDefault(ClipboardCaptureSource.UNKNOWN),
        truncated = getInt(getColumnIndexOrThrow("truncated")) == LENGTH_TRUNCATED,
        pinned = getInt(getColumnIndexOrThrow("pinned")) != 0,
    )

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun formatTime(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(epochMs))

    private data class Duplicate(val id: Long, val packageName: String)
    private data class MergeCandidate(val id: Long, val changedAt: Long, val packageName: String, val pinned: Boolean)
    private data class ExistingRow(
        val id: Long,
        val changedAt: Long,
        val changedAtText: String,
        val packageName: String,
        val userId: Int,
        val pinned: Boolean,
    )

    private companion object {
        // Tri-state in the existing INTEGER column; old 0/1 rows keep their original meaning.
        const val LENGTH_UNKNOWN = -1
        const val LENGTH_COMPLETE = 0
        const val LENGTH_TRUNCATED = 1
    }
}
