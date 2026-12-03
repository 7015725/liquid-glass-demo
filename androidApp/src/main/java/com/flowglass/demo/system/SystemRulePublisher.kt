package com.flowglass.demo.system

import android.content.Context
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshot
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.demo.system.trigger.permissionsGranted
import com.flowglass.demo.system.trigger.toSystemRuleEntry
import com.flowglass.demo.system.trigger.toTriggerRule
import com.flowglass.demo.xposed.SystemHookProtocol

/**
 * Hands the enabled rule set to the system-side runtime.
 *
 * The snapshot is written into a dedicated SharedPreferences group that the hook reads through
 * `readPreferences`, so no broadcast size limits apply and the app process does not have to be
 * alive when a rule fires. Publishing is idempotent: the version only moves when the rules
 * payload actually changes, which keeps the hook from re-parsing on every heartbeat.
 */
internal object SystemRulePublisher {

    private data class Accepted(
        val json: String?,
        val hash: String?,
        val version: String?,
    )

    @Volatile private var accepted: Accepted? = null
    @Volatile private var acceptedContext: Context? = null
    @Volatile private var retirementPending = false

    private fun cacheFor(context: Context): Accepted {
        val app = context.applicationContext
        val current = accepted
        if (current != null && acceptedContext === app) return current
        val prefs = app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
        return Accepted(
            prefs.getString(SystemRuleSnapshotCodec.KEY_JSON, null),
            prefs.getString(SystemRuleSnapshotCodec.KEY_HASH, null),
            prefs.getString(SystemRuleSnapshotCodec.KEY_VERSION, null),
        ).also {
            accepted = it
            acceptedContext = app
        }
    }

    /** Test seam: Robolectric reuses the app object, so a static cache must be reset. */
    internal fun resetCacheForTest() {
        accepted = null
        acceptedContext = null
    }

    /** Minimal surface so the pure part is unit-testable without Android. */
    internal interface Sink {
        fun get(key: String): String?

        /** One atomic write for JSON/hash/version; false means nothing was committed. */
        fun putAll(values: Map<String, String>): Boolean
    }

    fun publish(context: Context) {
        runCatching { publish(context, AppRuntime.of(context).load()) }
    }

    fun publish(
        context: Context,
        state: AppState,
        sinkOverride: Sink? = null,
    ): Boolean {
        // A revoked permission must retire the rule from the system snapshot as well. Publishing
        // every enabled command regardless of permissions would leave system_server executing a
        // rule the app can no longer legitimately observe.
        // Only SYSTEM entries belong in the hook snapshot. App-side rules are executed by the
        // app, and including them lets an app-only rule's size/count retire healthy system rules.
        val entries = state.autoCmds.mapNotNull { cmd ->
            cmd.takeIf { it.enabled && cmd.toTriggerRule().permissionsGranted(context) }
                ?.toEntry()
                ?.takeIf { it.executionSide == SystemActionWhitelist.EXECUTION_SYSTEM }
        }
        val previousIds = acceptedSystemIds(context)
        val sink: Sink = sinkOverride ?: object : Sink {
            private val prefs =
                context.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            private val cache = cacheFor(context)

            override fun get(key: String): String? = when (key) {
                SystemRuleSnapshotCodec.KEY_JSON -> cache.json
                SystemRuleSnapshotCodec.KEY_HASH -> cache.hash
                SystemRuleSnapshotCodec.KEY_VERSION -> cache.version
                else -> null
            }

            override fun putAll(values: Map<String, String>): Boolean {
                // Synchronous, single-editor write: the hook may be reading on the next heartbeat.
                // A failed commit must not be mistaken for a published rule set; SharedPreferences
                // updates its in-memory map before returning false, so keep our own last-accepted
                // cache and never read the possibly-dirty map back.
                val editor = prefs.edit()
                values.forEach { (key, value) -> editor.putString(key, value) }
                if (!editor.commit()) return false
                accepted = Accepted(
                    values[SystemRuleSnapshotCodec.KEY_JSON],
                    values[SystemRuleSnapshotCodec.KEY_HASH],
                    values[SystemRuleSnapshotCodec.KEY_VERSION],
                )
                acceptedContext = context.applicationContext
                return true
            }
        }
        val outcome = publishToSink(
            entries,
            sink,
            System.currentTimeMillis(),
            previousIds,
            retirementPending,
        ) { ids ->
            runCatching {
                context.applicationContext.sendBroadcast(
                    android.content.Intent(SystemHookProtocol.ACTION_RETIRE)
                        .setPackage("android")
                        .putExtra(SystemHookProtocol.EXTRA_RULE_IDS, ids.toTypedArray()),
                )
            }
        }
        if (outcome.failed) {
            // Fail closed: the old snapshot may contain a rule the user just disabled/revoked.
            // Retire every previously accepted system rule until a later commit succeeds.
            retirementPending = true
            return false
        }
        if (outcome.written != null) retirementPending = false
        outcome.written?.let {
            // The hook only re-reads the snapshot when told: an edit that does not change key
            // subscriptions would otherwise keep the old rules alive until the next reboot.
            runCatching {
                // Same shape as the config broadcasts: package filter, since the hook registers
                // its receiver dynamically inside system_server.
                context.applicationContext.sendBroadcast(
                    android.content.Intent(SystemHookProtocol.ACTION_RULES_UPDATED).setPackage("android"),
                )
            }
        }
        return outcome.written != null
    }

    internal data class PublishOutcome(
        val written: SystemRuleSnapshot?,
        val failed: Boolean,
    )

    /**
     * Testable commit path: wraps the sink so a failed atomic write is distinguishable from an
     * unchanged payload, and invokes [onRetire] with the previously accepted ids before returning.
     */
    internal fun publishToSink(
        entries: List<SystemRuleEntry>,
        sink: Sink,
        nowEpochMs: Long,
        previousIds: Set<String>,
        force: Boolean,
        onRetire: (Set<String>) -> Unit,
    ): PublishOutcome {
        var failed = false
        val tracking = object : Sink {
            override fun get(key: String): String? = sink.get(key)
            override fun putAll(values: Map<String, String>): Boolean {
                val ok = sink.putAll(values)
                if (!ok) failed = true
                return ok
            }
        }
        val written = publishInto(entries, tracking, nowEpochMs, force)
        if (failed) onRetire(previousIds)
        return PublishOutcome(written, failed)
    }

    /** IDs the hook actually accepted; ownership must follow this, not the live projection. */
    fun acceptedSystemIds(context: Context): Set<String> {
        val raw = cacheFor(context).json ?: return emptySet()
        val snapshot = SystemRuleSnapshotCodec.decode(raw) ?: return emptySet()
        return snapshot.rules
            .asSequence()
            .filter { it.executionSide == SystemActionWhitelist.EXECUTION_SYSTEM }
            .map { it.id }
            .toSet()
    }

    /**
     * Writes the snapshot unless the rules payload hash is unchanged.
     *
     * @return the snapshot that was written, or null when nothing changed.
     */
    private fun retire(sink: Sink, nowEpochMs: Long): SystemRuleSnapshot? {
        val emptyHash = SystemRuleSnapshotCodec.hash(
            SystemRuleSnapshotCodec.encodeRules(emptyList()),
        )
        if (emptyHash == sink.get(SystemRuleSnapshotCodec.KEY_HASH)) return null
        return writeSnapshot(emptyList(), sink, nowEpochMs, emptyHash)
    }

    internal fun publishInto(
        entries: List<SystemRuleEntry>,
        sink: Sink,
        nowEpochMs: Long,
        force: Boolean = false,
    ): SystemRuleSnapshot? {
        if (entries.size > SystemRuleSnapshotCodec.MAX_RULES) {
            // Never leave the previous snapshot alive: it may contain a rule the user just
            // disabled or revoked. An empty snapshot is the safe retirement.
            return retire(sink, nowEpochMs)
        }
        val rulesJson = SystemRuleSnapshotCodec.encodeRules(entries)
        val hash = SystemRuleSnapshotCodec.hash(rulesJson)
        if (!force && hash == sink.get(SystemRuleSnapshotCodec.KEY_HASH)) return null
        return writeSnapshot(entries, sink, nowEpochMs, hash, force)
    }

    private fun writeSnapshot(
        entries: List<SystemRuleEntry>,
        sink: Sink,
        nowEpochMs: Long,
        knownHash: String? = null,
        force: Boolean = false,
    ): SystemRuleSnapshot? {
        val rulesJson = SystemRuleSnapshotCodec.encodeRules(entries)
        val hash = knownHash ?: SystemRuleSnapshotCodec.hash(rulesJson)
        if (!force && entries.isEmpty() && hash == sink.get(SystemRuleSnapshotCodec.KEY_HASH)) return null
        val previous = sink.get(SystemRuleSnapshotCodec.KEY_VERSION)?.toLongOrNull() ?: 0L
        val snapshot = SystemRuleSnapshot(
            version = previous + 1,
            generatedAtEpochMs = nowEpochMs,
            rules = entries,
        )
        val raw = SystemRuleSnapshotCodec.encode(snapshot)
        if (raw.length > SystemRuleSnapshotCodec.MAX_CHARS) {
            return if (entries.isEmpty()) null else retire(sink, nowEpochMs)
        }
        val wrote = sink.putAll(
            mapOf(
                SystemRuleSnapshotCodec.KEY_JSON to raw,
                SystemRuleSnapshotCodec.KEY_HASH to hash,
                SystemRuleSnapshotCodec.KEY_VERSION to snapshot.version.toString(),
            ),
        )
        return snapshot.takeIf { wrote }
    }
}

private fun Cmd.toEntry(): SystemRuleEntry = toSystemRuleEntry()
