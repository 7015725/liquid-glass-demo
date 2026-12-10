package com.flowglass.demo.system.log

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.flowglass.engine.log.TraceEvent
import java.io.File

internal object LogExportFiles {
    const val AUTHORITY = "com.flowglass.demo.logfiles"

    fun write(
        context: Context,
        events: List<TraceEvent>,
        filter: LogFilter,
        exportedAt: Long = System.currentTimeMillis(),
    ): Uri {
        val appContext = context.applicationContext
        val dir = File(appContext.cacheDir, "log-exports").apply { mkdirs() }
        val file = File(dir, LogExport.fileName(exportedAt))
        file.writeBytes(LogExport.buildZip(events, filter, exportedAt))
        return FileProvider.getUriForFile(appContext, AUTHORITY, file)
    }
}
