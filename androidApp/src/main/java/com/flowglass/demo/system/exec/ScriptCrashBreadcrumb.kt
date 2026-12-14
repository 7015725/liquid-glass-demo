package com.flowglass.demo.system.exec

import android.content.Context

internal data class ScriptOperationSnapshot(
    val kind: String,
    val label: String,
    val scriptLength: Int,
    val startedAtMs: Long,
) {
    val isExecution: Boolean
        get() = kind.startsWith("action.")

    fun formatTag(): String {
        val safeLabel = label.replace(Regex("""[\r\n|]"""), " ").trim().take(64).ifEmpty { "unnamed" }
        return "$kind($safeLabel, chars=$scriptLength)"
    }
}

/**
 * Persists a minimal, source-code-free breadcrumb while a script action (Shell / JS / Java) is
 * running or the Sora script editor is open. Survives native crashes, OOM kills, and ANRs so the
 * next launch can attach the active script context to `ApplicationExitInfo` in `channels/crash/`.
 */
internal object ScriptCrashBreadcrumb {
    private const val PREFS = "flowglass_script_breadcrumb"
    private const val KEY_KIND = "kind"
    private const val KEY_LABEL = "label"
    private const val KEY_LEN = "script_len"
    private const val KEY_STARTED = "started_at"

    private val lock = Any()
    private val stack = ArrayDeque<ScriptOperationSnapshot>()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun markEnter(
        context: Context,
        kind: String,
        label: String,
        scriptLength: Int,
        nowMs: Long = System.currentTimeMillis(),
    ) = synchronized(lock) {
        val entry = ScriptOperationSnapshot(
            kind = kind.take(40),
            label = label.trim().take(64),
            scriptLength = scriptLength.coerceAtLeast(0),
            startedAtMs = nowMs,
        )
        stack.addLast(entry)
        persistLocked(context, entry)
    }

    fun markExit(context: Context) = synchronized(lock) {
        if (stack.isNotEmpty()) stack.removeLast()
        val top = stack.lastOrNull()
        if (top != null) {
            persistLocked(context, top)
        } else {
            prefs(context).edit().clear().apply()
        }
    }

    fun peekActive(): ScriptOperationSnapshot? = synchronized(lock) {
        stack.lastOrNull()
    }

    fun consumeLeftover(context: Context): ScriptOperationSnapshot? = synchronized(lock) {
        val sp = prefs(context)
        val kind = sp.getString(KEY_KIND, null)?.takeIf { it.isNotBlank() } ?: return@synchronized null
        val snapshot = ScriptOperationSnapshot(
            kind = kind,
            label = sp.getString(KEY_LABEL, "").orEmpty(),
            scriptLength = sp.getInt(KEY_LEN, 0),
            startedAtMs = sp.getLong(KEY_STARTED, 0L),
        )
        stack.clear()
        sp.edit().clear().commit()
        snapshot
    }

    internal fun resetForTest(context: Context) = synchronized(lock) {
        stack.clear()
        prefs(context).edit().clear().commit()
    }

    internal fun resetMemoryOnlyForTest() = synchronized(lock) {
        stack.clear()
    }

    private fun persistLocked(context: Context, entry: ScriptOperationSnapshot) {
        // commit, not apply: must hit disk before a native crash or OOM terminates the process.
        prefs(context).edit()
            .putString(KEY_KIND, entry.kind)
            .putString(KEY_LABEL, entry.label)
            .putInt(KEY_LEN, entry.scriptLength)
            .putLong(KEY_STARTED, entry.startedAtMs)
            .commit()
    }
}
