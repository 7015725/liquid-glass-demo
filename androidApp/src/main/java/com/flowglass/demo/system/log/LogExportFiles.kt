package com.flowglass.demo.system.log

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.flowglass.demo.system.compat.DeviceCapabilityProbe
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.engine.log.TraceEvent
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

internal object LogExportFiles {
    const val AUTHORITY = "com.flowglass.demo.logfiles"
    private const val MAX_CACHED_ZIPS = 5

    fun write(
        context: Context,
        events: List<TraceEvent>,
        filter: LogFilter,
        exportedAt: Long = System.currentTimeMillis(),
        diagnostics: DiagnosticLogStore? = runCatching { AppRuntime.of(context).diagnosticLogs }.getOrNull(),
        store: AppLogStore? = runCatching { AppRuntime.of(context).logStore }.getOrNull(),
    ): Uri {
        val appContext = context.applicationContext
        val dir = File(appContext.cacheDir, "log-exports").apply { mkdirs() }
        pruneCacheDir(dir)
        val fileName = LogExport.fileName(exportedAt)
        val finalFile = File(dir, fileName)
        val tempFile = File(dir, "$fileName.tmp")
        try {
            FileOutputStream(tempFile).use { out ->
                writeToStream(
                    context = appContext,
                    output = out,
                    events = events,
                    filter = filter,
                    exportedAt = exportedAt,
                    diagnostics = diagnostics,
                    store = store,
                )
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
            }
        } finally {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
        return FileProvider.getUriForFile(appContext, AUTHORITY, finalFile)
    }

    fun writeToStream(
        context: Context,
        output: OutputStream,
        events: List<TraceEvent>,
        filter: LogFilter,
        exportedAt: Long = System.currentTimeMillis(),
        diagnostics: DiagnosticLogStore? = runCatching { AppRuntime.of(context).diagnosticLogs }.getOrNull(),
        store: AppLogStore? = runCatching { AppRuntime.of(context).logStore }.getOrNull(),
    ) {
        val appContext = context.applicationContext
        val settings = LogSettings(appContext)
        store?.flush(1_000L)
        val channelFiles = diagnostics?.exportFiles().orEmpty()
        val metadata = LogExportMetadata(
            exportedAtEpochMs = exportedAt,
            appVersion = DiagnosticLogStore.resolveAppVersion(appContext),
            androidSdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            auditEnabled = settings.enabled,
            auditLevel = settings.level.name,
            retentionDays = settings.retentionDays,
            includeRawEvents = settings.includeRawEvents,
            channelSwitches = settings.channelSwitchesSnapshot(),
            sqliteDroppedCount = store?.droppedCount() ?: 0L,
            channelDroppedCounts = diagnostics?.droppedCountsSnapshot().orEmpty(),
        )
        val compatReportJson = runCatching { DeviceCapabilityProbe.reportJson(appContext) }.getOrNull()
        LogExport.writeFullZip(
            output = output,
            events = events,
            filter = filter,
            exportedAt = exportedAt,
            metadata = metadata,
            channelFiles = channelFiles,
            compatReportJson = compatReportJson,
        )
    }

    private fun pruneCacheDir(dir: File) {
        val files = dir.listFiles() ?: return
        files.filter { it.isFile && it.name.endsWith(".tmp") }.forEach { runCatching { it.delete() } }
        val zips = files.filter { it.isFile && it.name.endsWith(".zip") }
            .sortedByDescending { it.lastModified() }
        if (zips.size > MAX_CACHED_ZIPS) {
            zips.drop(MAX_CACHED_ZIPS).forEach { runCatching { it.delete() } }
        }
    }
}
