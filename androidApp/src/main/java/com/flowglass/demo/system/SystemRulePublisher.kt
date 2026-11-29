package com.flowglass.demo.system

import android.content.Context
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshot
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.demo.system.trigger.toSystemRuleEntry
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

    /** Minimal surface so the pure part is unit-testable without Android. */
    internal interface Sink {
        fun get(key: String): String?
        fun put(key: String, value: String)
    }

    fun publish(context: Context) {
        runCatching { publish(context, AppRuntime.of(context).load()) }
    }

    fun publish(context: Context, state: AppState) {
        val entries = state.autoCmds.mapNotNull { cmd -> cmd.takeIf { it.enabled }?.toEntry() }
        val sink = object : Sink {
            private val prefs =
                context.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)

            override fun get(key: String): String? = prefs.getString(key, null)

            override fun put(key: String, value: String) {
                // Synchronous write: the hook may be reading on the next heartbeat, and a lost
                // publish only delays a rule set by one cycle, never corrupts it.
                prefs.edit().putString(key, value).commit()
            }
        }
        publishInto(entries, sink, System.currentTimeMillis())?.let {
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
    }

    /**
     * Writes the snapshot unless the rules payload hash is unchanged.
     *
     * @return the snapshot that was written, or null when nothing changed.
     */
    internal fun publishInto(
        entries: List<SystemRuleEntry>,
        sink: Sink,
        nowEpochMs: Long,
    ): SystemRuleSnapshot? {
        val rulesJson = SystemRuleSnapshotCodec.encodeRules(entries)
        val hash = SystemRuleSnapshotCodec.hash(rulesJson)
        if (hash == sink.get(SystemRuleSnapshotCodec.KEY_HASH)) return null
        val previous = sink.get(SystemRuleSnapshotCodec.KEY_VERSION)?.toLongOrNull() ?: 0L
        val snapshot = SystemRuleSnapshot(
            version = previous + 1,
            generatedAtEpochMs = nowEpochMs,
            rules = entries,
        )
        val raw = SystemRuleSnapshotCodec.encode(snapshot)
        if (raw.length > SystemRuleSnapshotCodec.MAX_CHARS) return null
        sink.put(SystemRuleSnapshotCodec.KEY_JSON, raw)
        sink.put(SystemRuleSnapshotCodec.KEY_HASH, hash)
        sink.put(SystemRuleSnapshotCodec.KEY_VERSION, snapshot.version.toString())
        return snapshot
    }
}

private fun Cmd.toEntry(): SystemRuleEntry = toSystemRuleEntry()
