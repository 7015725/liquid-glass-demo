package com.flowglass.demo.system.clipboard

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ClipboardSettings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var retentionDays: Int
        get() = prefs.getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS)
        private set(value) = prefs.edit().putInt(KEY_RETENTION_DAYS, value).apply()

    // The instance is a preferences view. The mutex and token, unlike any screen or Activity,
    // are shared by all readers/writers of the app's single history database in this process.
    // A delayed trim holds no lock until it is ready to run; the SQL deletion itself does.
    suspend fun changeRetention(days: Int, shownDays: Int, confirmedShortening: Boolean = false): RetentionChange? =
        retentionLock.withLock {
            val next = days.coerceIn(1, 90)
            if (shownDays != retentionDays || next == shownDays || (next < shownDays) != confirmedShortening) {
                return@withLock null
            }
            val change = RetentionChange()
            lastRetentionChange = change
            retentionDays = next
            change
        }

    suspend fun trimHistory(store: ClipboardHistoryStore, accepted: RetentionChange? = null): Boolean =
        retentionLock.withLock {
            // A later change invalidates this confirmed operation even if the same days recur.
            if (accepted != null && accepted !== lastRetentionChange) return@withLock false
            store.trim(retentionDays = retentionDays, maxEntries = maxEntries)
            true
        }

    fun observeRetention(onChange: (Int) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_RETENTION_DAYS || key == null) onChange(retentionDays)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onChange(retentionDays)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    class RetentionChange internal constructor()

    var maxEntries: Int
        get() = prefs.getInt(KEY_MAX_ENTRIES, DEFAULT_MAX_ENTRIES)
        set(value) = prefs.edit().putInt(KEY_MAX_ENTRIES, value.coerceIn(100, 5_000)).apply()

    var mergeDuplicates: Boolean
        get() = prefs.getBoolean(KEY_MERGE_DUPLICATES, true)
        set(value) = prefs.edit().putBoolean(KEY_MERGE_DUPLICATES, value).apply()

    var ignoredPackages: Set<String>
        get() = prefs.getStringSet(KEY_IGNORED_PACKAGES, emptySet())
            .orEmpty()
            .filter { it.isNotBlank() }
            .toSet()
        set(value) {
            val clean = value.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            prefs.edit().putStringSet(KEY_IGNORED_PACKAGES, clean).apply()
        }

    fun isPackageIgnored(packageName: String): Boolean =
        packageName.isNotBlank() && packageName in ignoredPackages

    companion object {
        private val retentionLock = Mutex()
        private var lastRetentionChange: RetentionChange? = null

        const val PREFS = "flowglass_clipboard"
        const val DEFAULT_RETENTION_DAYS = 7
        const val DEFAULT_MAX_ENTRIES = 5_000
        private const val KEY_ENABLED = "enabled"
        private const val KEY_RETENTION_DAYS = "retention_days"
        private const val KEY_MAX_ENTRIES = "max_entries"
        private const val KEY_MERGE_DUPLICATES = "merge_duplicates"
        private const val KEY_IGNORED_PACKAGES = "ignored_packages"

        fun isEnabled(context: Context): Boolean = ClipboardSettings(context).enabled
    }
}
