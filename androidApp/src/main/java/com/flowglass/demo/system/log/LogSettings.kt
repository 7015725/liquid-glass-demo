package com.flowglass.demo.system.log

import android.content.Context
import com.flowglass.engine.log.TraceLevel

class LogSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var level: TraceLevel
        get() = runCatching { TraceLevel.valueOf(prefs.getString(KEY_LEVEL, TraceLevel.INFO.name)!!) }
            .getOrDefault(TraceLevel.INFO)
        set(value) = prefs.edit().putString(KEY_LEVEL, value.name).apply()

    var retentionDays: Int
        get() = prefs.getInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS).coerceIn(1, 365)
        set(value) = prefs.edit().putInt(KEY_RETENTION_DAYS, value.coerceIn(1, 365)).apply()

    var maxRows: Int
        get() = prefs.getInt(KEY_MAX_ROWS, DEFAULT_MAX_ROWS).coerceIn(1_000, 1_000_000)
        set(value) = prefs.edit().putInt(KEY_MAX_ROWS, value.coerceIn(1_000, 1_000_000)).apply()

    var includeRawEvents: Boolean
        get() = prefs.getBoolean(KEY_INCLUDE_RAW, true)
        set(value) = prefs.edit().putBoolean(KEY_INCLUDE_RAW, value).apply()

    var writeLogcat: Boolean
        get() = prefs.getBoolean(KEY_LOGCAT, true)
        set(value) = prefs.edit().putBoolean(KEY_LOGCAT, value).apply()

    var debugFileLogEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHANNEL_APP, enabled && DiagnosticChannel.APP.defaultEnabled)
        set(value) = prefs.edit().putBoolean(KEY_CHANNEL_APP, value).apply()

    var httpLogEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHANNEL_HTTP, enabled && DiagnosticChannel.HTTP.defaultEnabled)
        set(value) = prefs.edit().putBoolean(KEY_CHANNEL_HTTP, value).apply()

    var httpLogIncludeBodyAndHeaders: Boolean
        get() = prefs.getBoolean(KEY_HTTP_INCLUDE_BODY_HEADERS, false)
        set(value) = prefs.edit().putBoolean(KEY_HTTP_INCLUDE_BODY_HEADERS, value).apply()

    var scriptLogEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHANNEL_SCRIPT, enabled && DiagnosticChannel.SCRIPT.defaultEnabled)
        set(value) = prefs.edit().putBoolean(KEY_CHANNEL_SCRIPT, value).apply()

    var hookLogEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHANNEL_HOOK, enabled && DiagnosticChannel.HOOK.defaultEnabled)
        set(value) = prefs.edit().putBoolean(KEY_CHANNEL_HOOK, value).apply()

    var crashLogEnabled: Boolean
        get() = prefs.getBoolean(KEY_CHANNEL_CRASH, enabled && DiagnosticChannel.CRASH.defaultEnabled)
        set(value) = prefs.edit().putBoolean(KEY_CHANNEL_CRASH, value).apply()

    /** Single master toggle that enables or disables execution trace and all diagnostic channels together. */
    fun setAllLoggingEnabled(value: Boolean) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, value)
            .putBoolean(KEY_CHANNEL_APP, value)
            .putBoolean(KEY_CHANNEL_HTTP, value)
            .putBoolean(KEY_CHANNEL_SCRIPT, value)
            .putBoolean(KEY_CHANNEL_HOOK, value)
            .putBoolean(KEY_CHANNEL_CRASH, value)
            .apply()
    }

    internal val diagnosticLevel: DiagnosticLevel
        get() = DiagnosticLevel.fromTraceLevel(level)

    internal fun isChannelEnabled(channel: DiagnosticChannel): Boolean = when (channel) {
        DiagnosticChannel.APP -> debugFileLogEnabled
        DiagnosticChannel.HTTP -> httpLogEnabled
        DiagnosticChannel.SCRIPT -> scriptLogEnabled
        DiagnosticChannel.HOOK -> hookLogEnabled
        DiagnosticChannel.CRASH -> crashLogEnabled
    }

    internal fun setChannelEnabled(channel: DiagnosticChannel, enabled: Boolean) {
        when (channel) {
            DiagnosticChannel.APP -> debugFileLogEnabled = enabled
            DiagnosticChannel.HTTP -> httpLogEnabled = enabled
            DiagnosticChannel.SCRIPT -> scriptLogEnabled = enabled
            DiagnosticChannel.HOOK -> hookLogEnabled = enabled
            DiagnosticChannel.CRASH -> crashLogEnabled = enabled
        }
    }

    internal fun channelRetentionDays(channel: DiagnosticChannel): Int =
        prefs.getInt(retentionKey(channel), channel.defaultRetentionDays).coerceIn(1, 365)

    internal fun setChannelRetentionDays(channel: DiagnosticChannel, days: Int) {
        prefs.edit().putInt(retentionKey(channel), days.coerceIn(1, 365)).apply()
    }

    internal fun channelSwitchesSnapshot(): Map<String, Boolean> = buildMap {
        for (channel in DiagnosticChannel.entries) {
            put(channel.id, isChannelEnabled(channel))
        }
        put("http_include_body_headers", httpLogIncludeBodyAndHeaders)
    }

    fun accepts(eventLevel: TraceLevel): Boolean = enabled && eventLevel.ordinal <= level.ordinal

    private fun retentionKey(channel: DiagnosticChannel): String = "channel_${channel.id}_retention_days"

    private companion object {
        const val PREFS = "flowglass_logs"
        const val KEY_ENABLED = "enabled"
        const val KEY_LEVEL = "level"
        const val KEY_RETENTION_DAYS = "retention_days"
        const val KEY_MAX_ROWS = "max_rows"
        const val KEY_INCLUDE_RAW = "include_raw_events"
        const val KEY_LOGCAT = "write_logcat"
        const val KEY_CHANNEL_APP = "channel_app_enabled"
        const val KEY_CHANNEL_HTTP = "channel_http_enabled"
        const val KEY_HTTP_INCLUDE_BODY_HEADERS = "channel_http_include_body_headers"
        const val KEY_CHANNEL_SCRIPT = "channel_script_enabled"
        const val KEY_CHANNEL_HOOK = "channel_hook_enabled"
        const val KEY_CHANNEL_CRASH = "channel_crash_enabled"
        const val DEFAULT_RETENTION_DAYS = 7
        const val DEFAULT_MAX_ROWS = 50_000
    }
}
