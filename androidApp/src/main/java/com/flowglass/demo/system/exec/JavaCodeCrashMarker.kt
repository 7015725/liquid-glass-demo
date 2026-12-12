package com.flowglass.demo.system.exec

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger

/**
 * Survives a process death: written before a run, cleared after it. A leftover marker means the
 * last Java Code run took the app down, so the next launch can say so once.
 */
internal object JavaCodeCrashMarker {
    private const val PREFS = "java_code_run"
    private const val KEY_RUNNING = "running_since"
    private val lock = Any()
    private val activeRuns = AtomicInteger(0)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun markRunning(context: Context) = synchronized(lock) {
        activeRuns.incrementAndGet()
        // commit, not apply: the marker only matters if it survives an immediate process death.
        prefs(context).edit().putLong(KEY_RUNNING, System.currentTimeMillis()).commit()
    }

    fun clear(context: Context) = synchronized(lock) {
        val remaining = activeRuns.updateAndGet { current -> if (current > 0) current - 1 else 0 }
        if (remaining == 0) {
            prefs(context).edit().remove(KEY_RUNNING).apply()
        }
    }

    fun consumeCrash(context: Context): Boolean = synchronized(lock) {
        if (prefs(context).getLong(KEY_RUNNING, 0L) == 0L) return@synchronized false
        activeRuns.set(0)
        prefs(context).edit().remove(KEY_RUNNING).apply()
        true
    }
}
