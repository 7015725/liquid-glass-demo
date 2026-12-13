package com.flowglass.demo.system.log

import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide diagnostic logging facade. Safe to invoke before initialization (becomes a fast no-op)
 * and from any thread without blocking the caller.
 */
internal object FlowLog {
    private val storeRef = AtomicReference<DiagnosticLogStore?>(null)
    private val crashRef = AtomicReference<CrashLogHandler?>(null)

    fun install(store: DiagnosticLogStore, crashHandler: CrashLogHandler? = null) {
        storeRef.set(store)
        if (crashHandler != null) crashRef.set(crashHandler)
    }

    fun storeOrNull(): DiagnosticLogStore? = storeRef.get()

    fun isChannelEnabled(channel: DiagnosticChannel): Boolean =
        storeRef.get()?.settings?.isChannelEnabled(channel) == true

    fun app(
        level: DiagnosticLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        secretValues: List<String> = emptyList(),
        mirrorLogcat: Boolean = false,
    ) {
        storeRef.get()?.log(
            channel = DiagnosticChannel.APP,
            level = level,
            tag = tag,
            message = message,
            throwable = throwable,
            secretValues = secretValues,
            mirrorLogcat = mirrorLogcat,
        )
    }

    fun http(entry: HttpLogEntry, secretValues: List<String> = emptyList()) {
        storeRef.get()?.logHttp(entry, secretValues)
    }

    fun script(
        level: DiagnosticLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        secretValues: List<String> = emptyList(),
    ) {
        storeRef.get()?.log(
            channel = DiagnosticChannel.SCRIPT,
            level = level,
            tag = tag,
            message = message,
            throwable = throwable,
            secretValues = secretValues,
        )
    }

    fun hook(
        level: DiagnosticLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        storeRef.get()?.log(
            channel = DiagnosticChannel.HOOK,
            level = level,
            tag = tag,
            message = message,
            throwable = throwable,
        )
    }

    fun recordCrash(
        source: String,
        summary: String,
        throwable: Throwable? = null,
        extraTrace: String? = null,
    ) {
        crashRef.get()?.recordCrashEvent(source, summary, throwable, extraTrace)
            ?: storeRef.get()?.log(
                DiagnosticChannel.CRASH,
                DiagnosticLevel.ERROR,
                source,
                if (extraTrace.isNullOrBlank()) summary else "$summary\n$extraTrace",
                throwable,
            )
    }

    fun resetForTest() {
        storeRef.set(null)
        crashRef.set(null)
    }
}
