package com.flowglass.demo.system.log

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceJson
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.builtins.ListSerializer

internal object LogExport {
    const val MAX_ROWS = 50_000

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
            zip.putNextEntry(ZipEntry("logs.txt"))
            zip.write(renderText(events, filter, exportedAt, zone).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("logs.json"))
            zip.write(
                TraceJson.format.encodeToString(
                    ListSerializer(TraceEvent.serializer()), events,
                ).toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
        }
        return out.toByteArray()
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
