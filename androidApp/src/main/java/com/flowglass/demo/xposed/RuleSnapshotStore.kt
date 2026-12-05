package com.flowglass.demo.xposed

import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.triggerRules

internal data class RuleSetSnapshot(
    val version: Long,
    val rules: List<TriggerRule>,
    val entries: Map<String, SystemRuleEntry>,
    val generatedAtEpochMs: Long = 0L,
)

/**
 * Parsed view of the rule snapshot the app publishes into `SharedPreferences("system_runtime")`.
 *
 * The store is version-gated: the app only bumps the version when the rules payload changes, so a
 * heartbeat that arrives with the same hash costs one string compare and no parsing. A payload
 * that fails validation never clears the previous rule set — an unreadable snapshot must not take
 * working rules offline.
 */
internal class RuleSnapshotStore {

    @Volatile
    var snapshot = RuleSetSnapshot(-1L, emptyList(), emptyMap())
        private set

    private var appliedHash: String? = null
    private var retiredIds: Set<String> = emptySet()

    val currentRules: List<TriggerRule> get() = snapshot.rules

    /** Snapshot entries (with actions) keyed by rule id, used by the system-side executor. */
    val entryById: Map<String, SystemRuleEntry> get() = snapshot.entries

    val version: Long get() = snapshot.version

    /** @return true when a new snapshot was applied. */
    /**
     * Fail-closed retirement: remove named rules from the in-memory snapshot even when the new
     * snapshot could not be committed. A later successful [refresh] is authoritative and clears
     * this set, so a transient write failure cannot permanently disable a rule.
     */
    fun retire(ids: Set<String>, log: (String) -> Unit) = synchronized(this) {
        if (ids.isEmpty()) return@synchronized
        retiredIds = retiredIds + ids
        snapshot = snapshot.copy(
            rules = snapshot.rules.filterNot { it.id in retiredIds },
            entries = snapshot.entries.filterKeys { it !in retiredIds },
        )
        log("system-runtime retired rules=${ids.size} held=${snapshot.rules.size}")
    }

    fun refresh(prefs: Map<String, String>, log: (String) -> Unit): Boolean = synchronized(this) {
        val raw = prefs[SystemRuleSnapshotCodec.KEY_JSON] ?: return false
        val hash = prefs[SystemRuleSnapshotCodec.KEY_HASH] ?: SystemRuleSnapshotCodec.hash(raw)
        val incomingVersion = prefs[SystemRuleSnapshotCodec.KEY_VERSION]?.toLongOrNull() ?: -1L
        // A forced re-publish keeps the same rules hash and only moves the version. That is the
        // re-arm signal after a failed commit retired the old rules, so version must break the
        // hash short-circuit.
        if (hash == appliedHash && incomingVersion <= snapshot.version) return false
        val parsed = SystemRuleSnapshotCodec.decode(raw) ?: run {
            log("system-runtime snapshot rejected chars=${raw.length}")
            return false
        }
        // The app can publish through two channels (inline broadcast and preferences) and a
        // delayed older message must not roll the runtime back. A restore from backup writes a
        // lower version with a fresh timestamp and is still accepted.
        if (incomingVersion >= 0 && incomingVersion < snapshot.version &&
            parsed.generatedAtEpochMs < snapshot.generatedAtEpochMs
        ) {
            log("system-runtime stale snapshot ignored: v$incomingVersion < v${snapshot.version}")
            return false
        }
        val next = parsed.triggerRules()
        retiredIds = emptySet()
        snapshot = RuleSetSnapshot(
            parsed.version,
            next,
            parsed.rules.associateBy { it.id },
            parsed.generatedAtEpochMs,
        )
        appliedHash = hash
        log("system-runtime snapshot v=${parsed.version} rules=${next.size}")
        return true
    }
}
