package com.flowglass.demo.system.log

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Serializable
internal data class ExportedFileEntry(
    val path: String,
    val bytes: Long,
    val sha256: String,
)

@Serializable
internal data class LogExportMetadata(
    val exportedAtEpochMs: Long,
    val appVersion: String,
    val androidSdkInt: Int,
    val deviceModel: String,
    val auditEnabled: Boolean,
    val auditLevel: String,
    val retentionDays: Int,
    val includeRawEvents: Boolean,
    val channelSwitches: Map<String, Boolean>,
    val sqliteDroppedCount: Long,
    val channelDroppedCounts: Map<String, Long>,
    val files: List<ExportedFileEntry> = emptyList(),
)

internal object LogExport {
    const val MAX_ROWS = 50_000
    private val metaJson = Json { encodeDefaults = true }

    fun fileName(atEpochMs: Long, zone: TimeZone = TimeZone.getDefault()): String =
        "flowglass-logs-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
            .apply { timeZone = zone }
            .format(Date(atEpochMs)) + ".zip"

    fun buildZip(
        events: List<TraceEvent>,
        filter: LogFilter,
        exportedAt: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            writeBytesEntry(zip, "logs.txt", renderText(events, filter, exportedAt, zone).toByteArray(Charsets.UTF_8))
            writeBytesEntry(
                zip,
                "logs.json",
                TraceJson.format.encodeToString(ListSerializer(TraceEvent.serializer()), events)
                    .toByteArray(Charsets.UTF_8),
            )
        }
        return out.toByteArray()
    }

    fun writeFullZip(
        output: OutputStream,
        events: List<TraceEvent>,
        filter: LogFilter,
        exportedAt: Long,
        metadata: LogExportMetadata,
        channelFiles: List<ExportChannelFile>,
        zone: TimeZone = TimeZone.getDefault(),
        /** Redacted compatibility report attached automatically by the log ZIP exporter. */
        compatReportJson: String? = null,
    ) {
        val entries = mutableListOf<ExportedFileEntry>()
        ZipOutputStream(output).use { zip ->
            entries += writeBytesEntry(
                zip,
                "logs.txt",
                renderText(events, filter, exportedAt, zone).toByteArray(Charsets.UTF_8),
            )
            entries += writeBytesEntry(
                zip,
                "logs.json",
                TraceJson.format.encodeToString(ListSerializer(TraceEvent.serializer()), events)
                    .toByteArray(Charsets.UTF_8),
            )
            for (item in channelFiles) {
                if (!item.file.isFile) continue
                item.file.inputStream().use { input ->
                    entries += writeStreamEntry(zip, item.zipPath, input)
                }
            }
            if (!compatReportJson.isNullOrBlank()) {
                entries += writeBytesEntry(
                    zip,
                    "compat-report.json",
                    compatReportJson.toByteArray(Charsets.UTF_8),
                )
            }
            val finalMeta = metadata.copy(files = entries)
            val metaBytes = metaJson.encodeToString(LogExportMetadata.serializer(), finalMeta)
                .toByteArray(Charsets.UTF_8)
            zip.putNextEntry(ZipEntry("meta.json"))
            zip.write(metaBytes)
            zip.closeEntry()
        }
    }

    private fun writeBytesEntry(zip: ZipOutputStream, name: String, bytes: ByteArray): ExportedFileEntry {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return ExportedFileEntry(path = name, bytes = bytes.size.toLong(), sha256 = digest.toHex())
    }

    private fun writeStreamEntry(zip: ZipOutputStream, name: String, input: InputStream): ExportedFileEntry {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8_192)
        var total = 0L
        zip.putNextEntry(ZipEntry(name))
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            zip.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            total += read
        }
        zip.closeEntry()
        return ExportedFileEntry(path = name, bytes = total, sha256 = digest.digest().toHex())
    }

    private fun ByteArray.toHex(): String = joinToString("") { b ->
        String.format(Locale.US, "%02x", b.toInt() and 0xff)
    }

    private fun renderText(
        events: List<TraceEvent>,
        filter: LogFilter,
        exportedAt: Long,
        zone: TimeZone,
    ): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        return buildString {
            appendLine("Flowglass 日志导出")
            appendLine("导出时间：${format.format(Date(exportedAt))}")
            appendLine("级别：${filter.minLevel.name}")
            appendLine("类型：${filter.kinds.joinToString(",").ifBlank { "全部" }}")
            appendLine("状态：${filter.statuses.joinToString(",").ifBlank { "全部" }}")
            appendLine("搜索：${filter.search.ifBlank { "无" }}")
            appendLine("条数：${events.size}")
            appendLine()
            events.forEach { event ->
                appendLine(
                    "[${format.format(Date(event.atEpochMs))}] " +
                        "${event.level.name} ${event.kind.name}/${event.status.name} " +
                        "${event.ruleName ?: event.componentTypeId ?: "系统"} " +
                        "trace=${event.traceId}",
                )
                appendLine(event.message)
                if (event.detail.isNotBlank()) appendLine(event.detail)
                appendLine()
            }
        }
    }
}
