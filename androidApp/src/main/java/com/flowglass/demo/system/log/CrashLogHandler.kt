package com.flowglass.demo.system.log

import android.content.Context
import android.os.Build
import com.flowglass.demo.system.exec.ScriptCrashBreadcrumb
import com.flowglass.engine.log.TraceRedaction
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

internal class CrashLogHandler(
    private val crashDir: File,
    private val enabledProvider: () -> Boolean,
    private val previous: Thread.UncaughtExceptionHandler?,
    private val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
) : Thread.UncaughtExceptionHandler {
    private val handling = AtomicBoolean(false)

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (handling.compareAndSet(false, true)) {
            runCatching {
                if (enabledProvider()) {
                    val breadcrumb = ScriptCrashBreadcrumb.peekActive()
                        ?.let { " | breadcrumb=${it.formatTag()}" }
                        .orEmpty()
                    writeSync(
                        tag = "CRASH",
                        summary = "Uncaught exception on thread=${thread.name} (id=${thread.id})$breadcrumb",
                        throwable = throwable,
                    )
                }
            }
        }
        previous?.uncaughtException(thread, throwable)
    }

    fun recordCrashEvent(
        source: String,
        summary: String,
        throwable: Throwable? = null,
        extraTrace: String? = null,
    ) {
        if (!enabledProvider()) return
        runCatching {
            writeSync(tag = source, summary = summary, throwable = throwable, extraTrace = extraTrace)
        }
    }

    @Synchronized
    private fun writeSync(
        tag: String,
        summary: String,
        throwable: Throwable?,
        extraTrace: String? = null,
    ) {
        val now = clock()
        if (!crashDir.exists()) crashDir.mkdirs()
        val dateKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(now))
        val file = File(crashDir, "$dateKey.log")
        val existed = file.isFile && file.length() > 0L
        val safeSummary = TraceRedaction.redactFreeText(summary, maxChars = 2_048)
        val combinedStack = buildString {
            DiagnosticLogFormatter.formatThrowable(throwable)?.let { append(it) }
            val trimmedExtra = extraTrace?.trim().orEmpty()
            if (trimmedExtra.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(trimmedExtra)
            }
        }.takeIf { it.isNotEmpty() }
            ?.let { TraceRedaction.redactFreeText(it, maxChars = 12_288) }
        val record = DiagnosticRecord(
            atEpochMs = now,
            level = DiagnosticLevel.ERROR,
            tag = tag,
            message = "$safeSummary | version=$appVersion | sdk=${Build.VERSION.SDK_INT}",
            throwableStack = combinedStack,
        )
        val formatted = DiagnosticLogFormatter.format(record, zone) + "\n"
        FileOutputStream(file, true).use { fos ->
            OutputStreamWriter(fos, Charsets.UTF_8).use { writer ->
                if (!existed) {
                    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .apply { timeZone = zone }
                        .format(Date(now))
                    writer.write("===== session $ts | channel=crash | version=$appVersion =====\n")
                }
                writer.write(formatted)
                writer.flush()
            }
            runCatching { fos.fd.sync() }
        }
    }

    companion object {
        @Volatile
        private var installed: CrashLogHandler? = null

        @Synchronized
        fun installProcessDefault(context: Context, store: DiagnosticLogStore): CrashLogHandler {
            installed?.let { return it }
            val current = Thread.getDefaultUncaughtExceptionHandler()
            val handler = CrashLogHandler(
                crashDir = store.channelDir(DiagnosticChannel.CRASH),
                enabledProvider = { store.settings.crashLogEnabled },
                previous = if (current is CrashLogHandler) null else current,
                appVersion = DiagnosticLogStore.resolveAppVersion(context.applicationContext),
            )
            Thread.setDefaultUncaughtExceptionHandler(handler)
            installed = handler
            return handler
        }

        internal fun resetForTest() {
            installed = null
        }
    }
}
