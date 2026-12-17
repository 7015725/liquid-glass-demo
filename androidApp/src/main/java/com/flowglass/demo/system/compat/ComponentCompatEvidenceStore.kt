package com.flowglass.demo.system.compat

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class CompatEvidenceEnvelope(
    val records: List<CompatFailureEvidence> = emptyList(),
)

/**
 * Runtime-learned environment failures, isolated by `Build.FINGERPRINT + app versionCode`.
 * A ROM OTA or an app update changes the anchor, so stale failures stop affecting the report
 * and are pruned on the next read/write. Only short sanitized detail strings are stored.
 */
internal object ComponentCompatEvidenceStore {
    const val PREFS = "component_compat_evidence"
    private const val KEY_RECORDS = "records"
    private const val MAX_RECORDS = 128
    private const val MAX_DETAIL_CHARS = 240
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = false }
    private val lock = Any()

    fun currentFingerprint(): String = Build.FINGERPRINT.orEmpty().ifBlank { "unknown" }

    fun currentVersionCode(context: Context): Long = runCatching {
        val info = context.applicationContext.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }.getOrDefault(0L)

    /** Pure validity check used by both the store and OTA/version upgrade tests. */
    fun isCurrent(record: CompatFailureEvidence, fingerprint: String, versionCode: Long): Boolean =
        record.matches(fingerprint, versionCode)

    internal fun validRecords(
        records: List<CompatFailureEvidence>,
        fingerprint: String,
        versionCode: Long,
    ): Map<String, CompatFailureEvidence> = records
        .filter { isCurrent(it, fingerprint, versionCode) }
        .associateBy { it.typeId }

    fun all(context: Context): Map<String, CompatFailureEvidence> = synchronized(lock) {
        val stored = load(context)
        val fingerprint = currentFingerprint()
        val versionCode = currentVersionCode(context)
        val current = validRecords(stored, fingerprint, versionCode)
        if (current.size != stored.size) save(context, current.values.toList())
        current
    }

    fun evidence(context: Context): Map<String, CompatFailureEvidence> = all(context)

    fun record(
        context: Context,
        typeId: String,
        detail: String,
        reason: CompatReasonCode = CompatReasonCode.RUNTIME_VERIFIED_FAILED,
        atEpochMs: Long = System.currentTimeMillis(),
    ) {
        if (typeId.isBlank()) return
        synchronized(lock) {
            val fingerprint = currentFingerprint()
            val versionCode = currentVersionCode(context)
            val existing = validRecords(load(context), fingerprint, versionCode).toMutableMap()
            existing[typeId] = CompatFailureEvidence(
                typeId = typeId,
                fingerprint = fingerprint,
                versionCode = versionCode,
                reason = reason,
                detail = detail.trim().take(MAX_DETAIL_CHARS),
                atEpochMs = atEpochMs,
            )
            val trimmed = existing.values.sortedByDescending { it.atEpochMs }.take(MAX_RECORDS)
            save(context, trimmed)
        }
    }

    fun clear(context: Context, typeId: String) {
        synchronized(lock) {
            val fingerprint = currentFingerprint()
            val versionCode = currentVersionCode(context)
            val existing = validRecords(load(context), fingerprint, versionCode).toMutableMap()
            if (existing.remove(typeId) != null) {
                save(context, existing.values.toList())
            } else if (load(context).isNotEmpty()) {
                save(context, existing.values.toList())
            }
        }
    }

    internal fun clearAllForTest(context: Context) {
        synchronized(lock) { prefs(context).edit { clear() } }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context): List<CompatFailureEvidence> {
        val raw = prefs(context).getString(KEY_RECORDS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(CompatEvidenceEnvelope.serializer(), raw).records
        }.getOrDefault(emptyList())
    }

    private fun save(context: Context, records: List<CompatFailureEvidence>) {
        val raw = json.encodeToString(CompatEvidenceEnvelope.serializer(), CompatEvidenceEnvelope(records))
        prefs(context).edit { putString(KEY_RECORDS, raw) }
    }
}

/**
 * Conservative classifier for runtime failure attribution. Only explicit environment failures
 * are cached; transient network/script errors stay out of the compatibility store.
 */
internal object CompatFailureClassifier {
    private val rootCommandPatterns = listOf(
        "unknown command",
        "not found",
        "no such file or directory",
        "inaccessible or not found",
        "can't find service",
        "could not find service",
        "no shell command implementation",
    )
    private val permissionPatterns = listOf(
        "securityexception",
        "permission denial",
        "permission denied",
        "not allowed to",
        "verify_failed",
        "ecm",
    )
    private val unsupportedPatterns = listOf(
        "缺少执行层",
        "unsupported",
        "not supported",
        "requires android",
        "requires api",
        "only available on api",
        "operation not permitted",
        "not implemented",
    )

    fun classify(detail: String): CompatReasonCode? {
        val text = detail.lowercase()
        if (text.isBlank()) return null
        return when {
            rootCommandPatterns.any { it in text } -> CompatReasonCode.ROOT_CMD_UNSUPPORTED
            permissionPatterns.any { it in text } -> CompatReasonCode.RUNTIME_VERIFIED_FAILED
            unsupportedPatterns.any { it in text } -> CompatReasonCode.RUNTIME_VERIFIED_FAILED
            else -> null
        }
    }
}
