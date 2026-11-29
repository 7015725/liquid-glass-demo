package com.flowglass.engine.trigger

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the system-side runtime tells the app after a rule ran.
 *
 * The payload travels as one JSON extra on a protected broadcast: the app is not required to be
 * alive for the rule to run, so a missing receiver only loses the log line, never the execution.
 */
@Serializable
data class SystemRunReport(
    val ruleId: String,
    val ruleName: String,
    /** success | failed | app_only */
    val status: String,
    val durationMs: Long,
    val steps: Int = 0,
    val detail: String = "",
    val atEpochMs: Long = 0,
) {
    companion object {
        const val STATUS_SUCCESS = "success"
        const val STATUS_FAILED = "failed"
        const val STATUS_APP_ONLY = "app_only"
    }
}

object SystemRunReportCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(report: SystemRunReport): String = json.encodeToString(report)

    fun decode(raw: String?): SystemRunReport? {
        if (raw.isNullOrBlank() || raw.length > MAX_CHARS) return null
        return runCatching { json.decodeFromString<SystemRunReport>(raw) }.getOrNull()
    }

    private const val MAX_CHARS = 8 * 1024
}
