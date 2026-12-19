package com.flowglass.demo.system.dexkit

import android.content.Context
import android.os.Build
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Resolved concrete Java/DEX method coordinates cached by [HookResolutionCache]. */
@Serializable
data class ResolvedMethodDescriptor(
    val className: String,
    val methodName: String,
    val paramTypes: List<String> = emptyList(),
    val returnType: String = "",
    val descriptor: String = "",
)

/**
 * Cached result for one read-only system/SystemUI hook family lookup under a specific ROM
 * [Build.FINGERPRINT]. When [found] is false, the entry acts as a negative cache so repeated
 * launches do not re-scan the same ROM binary.
 */
@Serializable
data class SystemHookResolutionEntry(
    val familyName: String,
    val ruleId: String,
    val fingerprint: String,
    val found: Boolean,
    val candidates: List<ResolvedMethodDescriptor> = emptyList(),
    val checkedAtMs: Long = 0L,
    val note: String = "",
)

/**
 * Cached result for a target-app method search keyed by `(packageName, longVersionCode, queryHash)`.
 * Automatically invalidates when the target app upgrades to a different `longVersionCode`.
 */
@Serializable
data class AppMethodResolutionEntry(
    val packageName: String,
    val versionCode: Long,
    val queryHash: String,
    val found: Boolean,
    val candidates: List<ResolvedMethodDescriptor> = emptyList(),
    val checkedAtMs: Long = 0L,
    val note: String = "",
)

@Serializable
data class HookResolutionCacheState(
    val formatVersion: Int = FORMAT_VERSION,
    val systemEntries: Map<String, SystemHookResolutionEntry> = emptyMap(),
    val appEntries: Map<String, AppMethodResolutionEntry> = emptyMap(),
) {
    companion object {
        const val FORMAT_VERSION = 1
    }
}

/**
 * Main-app-only persistent cache for DexKit bytecode resolutions.
 *
 * - System/SystemUI entries invalidate automatically when `Build.FINGERPRINT` changes.
 * - Target-app method entries invalidate automatically when `(packageName, longVersionCode)` changes.
 * - Negative results (`found = false`) are persisted to prevent repeated expensive scans until
 *   fingerprint/version changes or the caller requests a forced refresh.
 */
class HookResolutionCache(
    private val cacheFile: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    fun loadState(): HookResolutionCacheState = synchronized(lock) {
        if (!cacheFile.isFile) return HookResolutionCacheState()
        val raw = runCatching { cacheFile.readText(Charsets.UTF_8) }.getOrNull()
            ?: return HookResolutionCacheState()
        val parsed = runCatching { json.decodeFromString<HookResolutionCacheState>(raw) }.getOrNull()
            ?: return HookResolutionCacheState()
        if (parsed.formatVersion != HookResolutionCacheState.FORMAT_VERSION) {
            return HookResolutionCacheState()
        }
        parsed
    }

    fun getSystemEntry(
        ruleId: String,
        fingerprint: String = defaultFingerprint(),
    ): SystemHookResolutionEntry? = synchronized(lock) {
        val entry = loadState().systemEntries[ruleId] ?: return null
        entry.takeIf { it.fingerprint == fingerprint }
    }

    fun putSystemEntry(entry: SystemHookResolutionEntry) = synchronized(lock) {
        val state = loadState()
        val updated = state.systemEntries.toMutableMap()
        updated[entry.ruleId] = entry.copy(
            checkedAtMs = if (entry.checkedAtMs > 0L) entry.checkedAtMs else clockMs(),
        )
        saveState(state.copy(systemEntries = updated))
    }

    fun getAppEntry(
        packageName: String,
        versionCode: Long,
        queryHash: String,
    ): AppMethodResolutionEntry? = synchronized(lock) {
        val key = appEntryKey(packageName, queryHash)
        val entry = loadState().appEntries[key] ?: return null
        entry.takeIf { it.versionCode == versionCode }
    }

    fun putAppEntry(entry: AppMethodResolutionEntry) = synchronized(lock) {
        val state = loadState()
        val updated = state.appEntries.toMutableMap()
        updated[appEntryKey(entry.packageName, entry.queryHash)] = entry.copy(
            checkedAtMs = if (entry.checkedAtMs > 0L) entry.checkedAtMs else clockMs(),
        )
        saveState(state.copy(appEntries = updated))
    }

    fun clearAll() = synchronized(lock) {
        runCatching {
            if (cacheFile.exists()) cacheFile.delete()
        }
    }

    fun statsForFingerprint(fingerprint: String = defaultFingerprint()): CacheStats = synchronized(lock) {
        val state = loadState()
        val validSystem = state.systemEntries.values.filter { it.fingerprint == fingerprint }
        CacheStats(
            validSystemEntries = validSystem.size,
            resolvedSystemHits = validSystem.count { it.found && it.candidates.isNotEmpty() },
            negativeSystemEntries = validSystem.count { !it.found },
            appEntries = state.appEntries.size,
        )
    }

    private fun saveState(state: HookResolutionCacheState) {
        val parent = cacheFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
        val encoded = json.encodeToString(HookResolutionCacheState.serializer(), state)
        tmp.writeText(encoded, Charsets.UTF_8)
        if (cacheFile.exists()) {
            cacheFile.delete()
        }
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.writeText(encoded, Charsets.UTF_8)
            tmp.delete()
        }
    }

    data class CacheStats(
        val validSystemEntries: Int,
        val resolvedSystemHits: Int,
        val negativeSystemEntries: Int,
        val appEntries: Int,
    )

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        fun forContext(context: Context): HookResolutionCache {
            val app = context.applicationContext ?: context
            val file = File(File(app.filesDir, "dexkit"), "hook-resolution-cache.json")
            return HookResolutionCache(file)
        }

        fun defaultFingerprint(): String =
            runCatching { Build.FINGERPRINT }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"

        internal fun appEntryKey(packageName: String, queryHash: String): String =
            "$packageName::$queryHash"

        fun stableHash(parts: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            parts.forEach { part ->
                digest.update(part.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }.take(24)
        }
    }
}
