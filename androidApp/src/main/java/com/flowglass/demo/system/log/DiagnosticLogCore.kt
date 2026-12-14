package com.flowglass.demo.system.log

import android.util.Log
import com.flowglass.engine.log.TraceLevel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal enum class DiagnosticLevel(
    val value: Int,
    val androidPriority: Int,
    val shortCode: Char,
    val label: String,
) {
    VERBOSE(2, Log.VERBOSE, 'V', "详细"),
    DEBUG(3, Log.DEBUG, 'D', "调试"),
    INFO(4, Log.INFO, 'I', "信息"),
    WARN(5, Log.WARN, 'W', "警告"),
    ERROR(6, Log.ERROR, 'E', "错误"),
    ;

    fun allows(min: DiagnosticLevel): Boolean = value >= min.value

    companion object {
        fun fromTraceLevel(level: TraceLevel): DiagnosticLevel = when (level) {
            TraceLevel.ERROR -> ERROR
            TraceLevel.WARN -> WARN
            TraceLevel.INFO -> INFO
            TraceLevel.DEBUG -> DEBUG
            TraceLevel.TRACE -> VERBOSE
        }

        fun fromShortCode(code: Char): DiagnosticLevel? = entries.firstOrNull { it.shortCode == code }
    }
}

internal enum class DiagnosticChannel(
    val id: String,
    val dirName: String,
    val title: String,
    val subtitle: String,
    val defaultEnabled: Boolean,
    val defaultRetentionDays: Int,
    val maxFileBytes: Long,
    val maxDirBytes: Long,
) {
    APP(
        id = "app",
        dirName = "app",
        title = "应用调试",
        subtitle = "启动、触发器宿主、引擎边界与系统诊断",
        defaultEnabled = false,
        defaultRetentionDays = 3,
        maxFileBytes = 5L * 1024L * 1024L,
        maxDirBytes = 20L * 1024L * 1024L,
    ),
    HTTP(
        id = "http",
        dirName = "http",
        title = "HTTP 请求",
        subtitle = "HTTP 请求动作、下载动作与入站触发器（已脱敏）",
        defaultEnabled = false,
        defaultRetentionDays = 2,
        maxFileBytes = 5L * 1024L * 1024L,
        maxDirBytes = 20L * 1024L * 1024L,
    ),
    SCRIPT(
        id = "script",
        dirName = "script",
        title = "脚本输出",
        subtitle = "JavaScript 与 Java 脚本输出、执行耗时与异常",
        defaultEnabled = false,
        defaultRetentionDays = 3,
        maxFileBytes = 5L * 1024L * 1024L,
        maxDirBytes = 20L * 1024L * 1024L,
    ),
    HOOK(
        id = "hook",
        dirName = "hook",
        title = "方法钩子",
        subtitle = "LSPosed / 方法钩子 / SystemUI 只读诊断事件",
        defaultEnabled = false,
        defaultRetentionDays = 2,
        maxFileBytes = 5L * 1024L * 1024L,
        maxDirBytes = 20L * 1024L * 1024L,
    ),
    CRASH(
        id = "crash",
        dirName = "crash",
        title = "崩溃日志",
        subtitle = "未捕获异常与脚本崩溃同步落盘记录",
        defaultEnabled = true,
        defaultRetentionDays = 14,
        maxFileBytes = 2L * 1024L * 1024L,
        maxDirBytes = 10L * 1024L * 1024L,
    ),
}

internal data class DiagnosticRecord(
    val atEpochMs: Long,
    val level: DiagnosticLevel,
    val tag: String,
    val message: String,
    val throwableStack: String? = null,
)

internal object DiagnosticLogFormatter {
    fun format(record: DiagnosticRecord, zone: TimeZone = TimeZone.getDefault()): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            .apply { timeZone = zone }
            .format(Date(record.atEpochMs))
        val safeTag = record.tag.replace('\n', ' ').replace('\r', ' ').ifBlank { "FlowGlass" }
        val base = "$ts ${record.level.shortCode}/$safeTag: ${record.message}"
        return if (record.throwableStack.isNullOrBlank()) {
            base
        } else {
            "$base\n${record.throwableStack.trimEnd()}"
        }
    }

    fun formatThrowable(throwable: Throwable?): String? {
        if (throwable == null) return null
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }
}

@Serializable
internal enum class HttpDirection {
    OUTBOUND,
    INBOUND,
}

@Serializable
internal data class HttpLogEntry(
    val direction: HttpDirection,
    val method: String,
    val url: String,
    val statusCode: Int? = null,
    val durationMs: Long = 0L,
    val requestHeaders: Map<String, String> = emptyMap(),
    val responseHeaders: Map<String, String> = emptyMap(),
    val requestBody: String? = null,
    val responseBody: String? = null,
    val error: String? = null,
    val traceId: String? = null,
) {
    companion object {
        const val MARKER = " | HTTP_JSON="
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        fun formatMessage(entry: HttpLogEntry): String {
            val dirTag = if (entry.direction == HttpDirection.OUTBOUND) "OUT" else "IN"
            val statusText = entry.statusCode?.toString() ?: "ERR"
            val summary = "$dirTag ${entry.method} ${entry.url} -> $statusText (${entry.durationMs}ms)"
            val encoded = json.encodeToString(serializer(), entry)
            return "$summary$MARKER$encoded"
        }

        fun tryParseLine(line: String): HttpLogEntry? {
            val idx = line.indexOf(MARKER)
            if (idx < 0) return null
            val rawJson = line.substring(idx + MARKER.length).trim()
            if (rawJson.isEmpty()) return null
            return runCatching { json.decodeFromString(serializer(), rawJson) }.getOrNull()
        }
    }
}
