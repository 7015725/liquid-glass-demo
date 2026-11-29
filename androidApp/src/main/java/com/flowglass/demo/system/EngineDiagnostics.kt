package com.flowglass.demo.system

import android.content.Context

/**
 * Breadcrumbs for the three moments that decide whether the engine listens after a reboot:
 * the boot broadcast, the "should I start?" decision, and the service actually running.
 *
 * The UI shows them together because "引擎已暂停" alone cannot tell a user-paused engine from a
 * service the system never started.
 */
internal object EngineDiagnostics {

    private const val PREFS = "engine_diag"
    private const val KEY_BOOT_AT = "boot_at"
    private const val KEY_DECISION_AT = "decision_at"
    private const val KEY_DECISION = "decision"
    private const val KEY_SERVICE_AT = "service_at"
    private const val KEY_SWITCH = "engine_switch"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun recordBoot(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_BOOT_AT, at).apply()
    }

    fun recordDecision(context: Context, decision: String, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_DECISION_AT, at).putString(KEY_DECISION, decision).apply()
    }

    fun recordEngineSwitch(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_SWITCH, on).apply()
    }

    fun engineSwitch(context: Context): Boolean = prefs(context).getBoolean(KEY_SWITCH, false)

    fun recordServiceStart(context: Context, at: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_SERVICE_AT, at).apply()
    }

    data class Snapshot(
        val bootAt: Long,
        val decisionAt: Long,
        val decision: String,
        val serviceAt: Long,
    )

    fun snapshot(context: Context): Snapshot {
        val store = prefs(context)
        return Snapshot(
            bootAt = store.getLong(KEY_BOOT_AT, 0),
            decisionAt = store.getLong(KEY_DECISION_AT, 0),
            decision = store.getString(KEY_DECISION, "").orEmpty(),
            serviceAt = store.getLong(KEY_SERVICE_AT, 0),
        )
    }
}
