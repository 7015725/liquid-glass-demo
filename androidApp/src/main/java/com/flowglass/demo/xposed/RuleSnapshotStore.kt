package com.flowglass.demo.xposed

import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.triggerRules

internal data class RuleSetSnapshot(
    val version: Long,
    val rules: List<TriggerRule>,
    val entries: Map<String, SystemRuleEntry>,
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

    val currentRules: List<TriggerRule> get() = snapshot.rules

    /** Snapshot entries (with actions) keyed by rule id, used by the system-side executor. */
    val entryById: Map<String, SystemRuleEntry> get() = snapshot.entries

    val version: Long get() = snapshot.version

    /** @return true when a new snapshot was applied. */
    fun refresh(prefs: Map<String, String>, log: (String) -> Unit): Boolean = synchronized(this) {
        val raw = prefs[SystemRuleSnapshotCodec.KEY_JSON] ?: return false
        val hash = prefs[SystemRuleSnapshotCodec.KEY_HASH] ?: SystemRuleSnapshotCodec.hash(raw)
        if (hash == appliedHash) return false
        val parsed = SystemRuleSnapshotCodec.decode(raw) ?: run {
            log("system-runtime snapshot rejected chars=${raw.length}")
            return false
        }
        val next = parsed.triggerRules()
        snapshot = RuleSetSnapshot(parsed.version, next, parsed.rules.associateBy { it.id })
        appliedHash = hash
        log("system-runtime snapshot v=${parsed.version} rules=${next.size}")
        return true
    }
}
