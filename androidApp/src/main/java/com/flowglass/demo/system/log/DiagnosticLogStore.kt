package com.flowglass.demo.system.log

import android.content.Context
import android.util.Log
import com.flowglass.engine.log.TraceRedaction
import java.io.Closeable
import java.io.File
import java.util.EnumMap
import java.util.TimeZone

internal data class ExportChannelFile(
    val zipPath: String,
    val file: File,
)

internal data class ChannelStatus(
    val channel: DiagnosticChannel,
    val enabled: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val droppedCount: Long,
    val activeFile: File,
)

internal class DiagnosticLogStore(
    val rootDir: File,
    val settings: LogSettings,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
    private val appVersion: String = "unknown",
    private val fallbackLog: (String, Throwable?) -> Unit = { msg, err ->
        if (err != null) Log.w(TAG, msg, err) else Log.w(TAG, msg)
    },
) : Closeable {
    private val sinkLock = Any()
    private val sinks = EnumMap<DiagnosticChannel, AsyncFileLogSink>(DiagnosticChannel::class.java)

    constructor(context: Context, settings: LogSettings = LogSettings(context)) : this(
        rootDir = File(context.applicationContext.filesDir, ROOT_DIR_NAME),
        settings = settings,
        appVersion = resolveAppVersion(context.applicationContext),
    )

    fun channelDir(channel: DiagnosticChannel): File = File(rootDir, channel.dirName)

    fun log(
        channel: DiagnosticChannel,
        level: DiagnosticLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        secretValues: List<String> = emptyList(),
        mirrorLogcat: Boolean = false,
    ) {
        if (mirrorLogcat && settings.writeLogcat) {
            val safe = TraceRedaction.redactFreeText(message, secretValues, maxChars = LOGCAT_MAX_CHARS)
            if (throwable != null) {
                Log.println(level.androidPriority, tag, "$safe\n${Log.getStackTraceString(throwable)}")
            } else {
                Log.println(level.androidPriority, tag, safe)
            }
        }
        if (!settings.isChannelEnabled(channel)) return
        if (channel == DiagnosticChannel.APP && !level.allows(settings.diagnosticLevel)) return
        val redactedMsg = TraceRedaction.redactFreeText(message, secretValues, maxChars = MAX_LINE_CHARS)
        val stack = DiagnosticLogFormatter.formatThrowable(throwable)
            ?.let { TraceRedaction.redactFreeText(it, secretValues, maxChars = MAX_STACK_CHARS) }
        sinkFor(channel).print(
            DiagnosticRecord(
                atEpochMs = clock(),
                level = level,
                tag = tag,
                message = redactedMsg,
                throwableStack = stack,
            ),
        )
    }

    fun logHttp(
        entry: HttpLogEntry,
        secretValues: List<String> = emptyList(),
    ) {
        if (!settings.httpLogEnabled) return
        val includeDetails = settings.httpLogIncludeBodyAndHeaders
        val sanitized = HttpLogEntry(
            direction = entry.direction,
            method = entry.method.uppercase(),
            url = TraceRedaction.redactUrl(entry.url, secretValues),
            statusCode = entry.statusCode,
            durationMs = entry.durationMs,
            requestHeaders = if (includeDetails) TraceRedaction.redactHeaders(entry.requestHeaders, secretValues) else emptyMap(),
            responseHeaders = if (includeDetails) TraceRedaction.redactHeaders(entry.responseHeaders, secretValues) else emptyMap(),
            requestBody = if (includeDetails) {
                entry.requestBody?.let { TraceRedaction.redactFreeText(it, secretValues, maxChars = MAX_BODY_CHARS) }
            } else null,
            responseBody = if (includeDetails) {
                entry.responseBody?.let { TraceRedaction.redactFreeText(it, secretValues, maxChars = MAX_BODY_CHARS) }
            } else null,
            error = entry.error?.let { TraceRedaction.redactFreeText(it, secretValues, maxChars = 512) },
            traceId = entry.traceId,
        )
        val level = when {
            sanitized.error != null -> DiagnosticLevel.ERROR
            (sanitized.statusCode ?: 0) >= 400 -> DiagnosticLevel.WARN
            else -> DiagnosticLevel.INFO
        }
        sinkFor(DiagnosticChannel.HTTP).print(
            DiagnosticRecord(
                atEpochMs = clock(),
                level = level,
                tag = "HTTP",
                message = HttpLogEntry.formatMessage(sanitized),
            ),
        )
    }

    fun readChannelTail(
        channel: DiagnosticChannel,
        maxLines: Int = TailLogReader.DEFAULT_MAX_LINES,
        maxBytes: Int = TailLogReader.DEFAULT_MAX_BYTES,
    ): TailReadResult {
        existingSink(channel)?.flush(1_000L)
        val file = latestFileFor(channel) ?: return TailReadResult(emptyList(), fileBytes = 0L, truncated = false)
        return TailLogReader.readTail(file, maxLines = maxLines, maxBytes = maxBytes)
    }

    fun clearChannel(channel: DiagnosticChannel) {
        val existing = existingSink(channel)
        if (existing != null) {
            existing.clear(2_000L)
        } else {
            val dir = channelDir(channel)
            if (dir.isDirectory) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile && (file.name.endsWith(".log") || file.name.endsWith(".log.bak"))) {
                        file.delete()
                    }
                }
            }
            if (settings.isChannelEnabled(channel) || dir.exists()) {
                sinkFor(channel).clear(2_000L)
            }
        }
    }

    fun clearAll() {
        for (channel in DiagnosticChannel.entries) {
            clearChannel(channel)
        }
    }

    fun trimAll() {
        for (channel in DiagnosticChannel.entries) {
            val existing = existingSink(channel)
            if (existing != null) {
                existing.trimNow(2_000L)
            } else if (channelDir(channel).isDirectory) {
                sinkFor(channel).trimNow(2_000L)
            }
        }
    }

    fun flushAll(timeoutMs: Long = 2_000L) {
        val activeSinks = synchronized(sinkLock) { sinks.values.toList() }
        for (sink in activeSinks) {
            sink.flush(timeoutMs)
        }
    }

    fun channelStatuses(): List<ChannelStatus> = DiagnosticChannel.entries.map { channel ->
        val files = listFilesFor(channel)
        val existing = existingSink(channel)
        ChannelStatus(
            channel = channel,
            enabled = settings.isChannelEnabled(channel),
            fileCount = files.size,
            totalBytes = files.sumOf { it.length() },
            droppedCount = existing?.droppedCount() ?: 0L,
            activeFile = latestFileFor(channel) ?: File(channelDir(channel), "empty.log"),
        )
    }

    fun droppedCountsSnapshot(): Map<String, Long> = buildMap {
        for (channel in DiagnosticChannel.entries) {
            put(channel.id, existingSink(channel)?.droppedCount() ?: 0L)
        }
    }

    fun exportFiles(): List<ExportChannelFile> {
        flushAll(1_500L)
        return buildList {
            for (channel in DiagnosticChannel.entries) {
                for (file in listFilesFor(channel)) {
                    add(ExportChannelFile(zipPath = "channels/${channel.dirName}/${file.name}", file = file))
                }
            }
        }
    }

    override fun close() {
        val activeSinks = synchronized(sinkLock) {
            val list = sinks.values.toList()
            sinks.clear()
            list
        }
        for (sink in activeSinks) {
            sink.close()
        }
    }

    private fun existingSink(channel: DiagnosticChannel): AsyncFileLogSink? =
        synchronized(sinkLock) { sinks[channel] }

    private fun sinkFor(channel: DiagnosticChannel): AsyncFileLogSink = synchronized(sinkLock) {
        sinks.getOrPut(channel) {
            AsyncFileLogSink(
                dir = channelDir(channel),
                channel = channel,
                retentionDaysProvider = { settings.channelRetentionDays(channel) },
                maxFileBytes = channel.maxFileBytes,
                maxDirBytes = channel.maxDirBytes,
                clock = clock,
                zone = zone,
                appVersion = appVersion,
                fallbackLog = fallbackLog,
            )
        }
    }

    private fun listFilesFor(channel: DiagnosticChannel): List<File> {
        val dir = channelDir(channel)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { file ->
            file.isFile && (file.name.endsWith(".log") || file.name.endsWith(".log.bak"))
        }?.sortedByDescending { it.name }.orEmpty()
    }

    private fun latestFileFor(channel: DiagnosticChannel): File? {
        val files = listFilesFor(channel)
        return files.firstOrNull { it.name.endsWith(".log") } ?: files.firstOrNull()
    }

    companion object {
        const val ROOT_DIR_NAME = "logs"
        private const val TAG = "FlowGlassDiagLog"
        private const val LOGCAT_MAX_CHARS = 800
        private const val MAX_LINE_CHARS = 4_096
        private const val MAX_STACK_CHARS = 8_192
        private const val MAX_BODY_CHARS = 2_048

        fun resolveAppVersion(context: Context): String = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "unknown"
        }.getOrDefault("unknown")
    }
}
