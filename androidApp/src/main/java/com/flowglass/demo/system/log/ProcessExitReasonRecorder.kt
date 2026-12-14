package com.flowglass.demo.system.log

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.flowglass.demo.system.exec.ScriptOperationSnapshot
import com.flowglass.engine.log.TraceRedaction
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal data class ProcessExitSnapshot(
    val timestampMs: Long,
    val pid: Int,
    val processName: String,
    val reason: Int,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val description: String?,
    val traceBytes: ByteArray?,
)

/**
 * Collects historical abnormal process exits from Android 11+ [ActivityManager.getHistoricalProcessExitReasons]
 * (Native SIGSEGV/SIGABRT, ANR, foreground OOM/LMK, excessive resource kills, uncaught Java crashes)
 * and persists deduplicated, redacted crash records into `channels/crash/`.
 */
internal object ProcessExitReasonRecorder {
    private const val PREFS = "flowglass_crash_exit_state"
    private const val KEY_LAST_EXIT_TS = "last_recorded_exit_ts"
    private const val MAX_QUERY_EXITS = 10
    private const val MAX_TRACE_READ_BYTES = 512 * 1024
    private const val MAX_TRACE_CHARS = 8_000
    private const val IMPORTANCE_VISIBLE_THRESHOLD = 200 // RunningAppProcessInfo.IMPORTANCE_VISIBLE

    // Fatal Unix crash signals (SIGILL, SIGTRAP, SIGABRT, SIGBUS, SIGFPE, SIGSEGV, SIGSYS).
    private val FATAL_SIGNALS = setOf(4, 5, 6, 7, 8, 11, 31)

    // Stable ApplicationExitInfo reason constants (API 30+).
    private const val REASON_SIGNALED = 2
    private const val REASON_LOW_MEMORY = 3
    private const val REASON_CRASH = 4
    private const val REASON_CRASH_NATIVE = 5
    private const val REASON_ANR = 6
    private const val REASON_INITIALIZATION_FAILURE = 7
    private const val REASON_EXCESSIVE_RESOURCE_USAGE = 9

    private val lock = Any()

    fun collectAndRecordAsync(
        context: Context,
        leftoverBreadcrumb: ScriptOperationSnapshot?,
        javaCodeMarkerAlreadyRecorded: Boolean = false,
    ) {
        val app = context.applicationContext
        Thread({
            runCatching {
                val snapshots = querySystemExits(app)
                recordSnapshots(
                    context = app,
                    snapshots = snapshots,
                    leftoverBreadcrumb = leftoverBreadcrumb,
                    javaCodeMarkerAlreadyRecorded = javaCodeMarkerAlreadyRecorded,
                )
            }
        }, "flowglass-exit-recorder").apply {
            isDaemon = true
            start()
        }
    }

    internal fun recordSnapshots(
        context: Context,
        snapshots: List<ProcessExitSnapshot>,
        leftoverBreadcrumb: ScriptOperationSnapshot?,
        javaCodeMarkerAlreadyRecorded: Boolean = false,
    ): Int = synchronized(lock) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val watermark = prefs.getLong(KEY_LAST_EXIT_TS, 0L)

        val unseen = snapshots
            .filter { it.timestampMs > watermark }
            .sortedBy { it.timestampMs }

        if (unseen.isNotEmpty()) {
            val maxTs = unseen.maxOf { it.timestampMs }
            prefs.edit().putLong(KEY_LAST_EXIT_TS, maxTs).commit()
        }

        val crashExits = unseen.filter { shouldRecord(it, breadcrumbMatches(it, leftoverBreadcrumb)) }
        var recorded = 0

        for ((index, exit) in crashExits.withIndex()) {
            // Attach any leftover script/editor breadcrumb to the most recent matching abnormal exit.
            val attached = if (index == crashExits.lastIndex && breadcrumbMatches(exit, leftoverBreadcrumb)) {
                leftoverBreadcrumb
            } else null
            val summary = formatSummary(exit, attached)
            val trace = extractTraceSummary(exit.traceBytes)
            FlowLog.recordCrash(
                source = "ProcessExitInfo",
                summary = summary,
                throwable = null,
                extraTrace = trace,
            )
            recorded++
        }

        // Fallback when ApplicationExitInfo has no new abnormal entry (e.g. Android 10 or truncated
        // history): only an active script *execution* breadcrumb implies an abnormal crash; an open
        // editor alone can be closed cleanly by swiping the task away in Recents.
        if (recorded == 0 && leftoverBreadcrumb != null && leftoverBreadcrumb.isExecution) {
            val alreadyCovered = javaCodeMarkerAlreadyRecorded && leftoverBreadcrumb.kind == "action.java_code"
            if (!alreadyCovered) {
                FlowLog.recordCrash(
                    source = "ScriptCrashBreadcrumb",
                    summary = "上次脚本动作执行期间进程异常退出 | breadcrumb=${leftoverBreadcrumb.formatTag()}",
                )
                recorded++
            }
        }
        recorded
    }

    internal fun resetForTest(context: Context) = synchronized(lock) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun querySystemExits(context: Context): List<ProcessExitSnapshot> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val list = runCatching {
            am.getHistoricalProcessExitReasons(context.packageName, 0, MAX_QUERY_EXITS)
        }.getOrNull().orEmpty()
        return list.map { info -> snapshotOf(info) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun snapshotOf(info: ApplicationExitInfo): ProcessExitSnapshot {
        val traceBytes = if (shouldReadTrace(info.reason)) {
            runCatching {
                info.traceInputStream?.use { readBounded(it, MAX_TRACE_READ_BYTES) }
            }.getOrNull()
        } else null
        return ProcessExitSnapshot(
            timestampMs = info.timestamp,
            pid = info.pid,
            processName = info.processName.orEmpty(),
            reason = info.reason,
            status = info.status,
            importance = info.importance,
            pssKb = info.pss,
            rssKb = info.rss,
            description = info.description,
            traceBytes = traceBytes,
        )
    }

    private fun breadcrumbMatches(
        exit: ProcessExitSnapshot,
        breadcrumb: ScriptOperationSnapshot?,
    ): Boolean {
        if (breadcrumb == null) return false
        if (breadcrumb.startedAtMs <= 0L) return true
        return exit.timestampMs + BREADCRUMB_CLOCK_SKEW_MS >= breadcrumb.startedAtMs
    }

    private const val BREADCRUMB_CLOCK_SKEW_MS = 1_000L

    private fun shouldReadTrace(reason: Int): Boolean =
        reason == REASON_CRASH || reason == REASON_CRASH_NATIVE || reason == REASON_ANR

    private fun shouldRecord(exit: ProcessExitSnapshot, hasBreadcrumb: Boolean): Boolean = when (exit.reason) {
        REASON_CRASH,
        REASON_CRASH_NATIVE,
        REASON_ANR,
        REASON_INITIALIZATION_FAILURE,
        REASON_EXCESSIVE_RESOURCE_USAGE -> true
        REASON_LOW_MEMORY -> exit.importance <= IMPORTANCE_VISIBLE_THRESHOLD || hasBreadcrumb
        REASON_SIGNALED -> exit.status in FATAL_SIGNALS ||
            exit.importance <= IMPORTANCE_VISIBLE_THRESHOLD ||
            hasBreadcrumb
        else -> false
    }

    private fun formatSummary(exit: ProcessExitSnapshot, breadcrumb: ScriptOperationSnapshot?): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getDefault() }
            .format(Date(exit.timestampMs))
        val pssMb = exit.pssKb / 1024L
        val rssMb = exit.rssKb / 1024L
        return buildString {
            append("reason=").append(reasonLabel(exit.reason))
            append(" status=").append(exit.status)
            append(" pid=").append(exit.pid)
            if (exit.processName.isNotBlank()) append(" proc=").append(exit.processName)
            append(" importance=").append(exit.importance)
            append(" pss=").append(pssMb).append("MB")
            append(" rss=").append(rssMb).append("MB")
            append(" at=").append(ts)
            exit.description?.trim()?.takeIf { it.isNotEmpty() }?.let {
                append(" | desc=").append(it.take(300))
            }
            if (breadcrumb != null) {
                append(" | breadcrumb=").append(breadcrumb.formatTag())
            }
        }
    }

    private fun reasonLabel(reason: Int): String = when (reason) {
        REASON_SIGNALED -> "SIGNALED"
        REASON_LOW_MEMORY -> "LOW_MEMORY"
        REASON_CRASH -> "CRASH"
        REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        REASON_ANR -> "ANR"
        REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        else -> "REASON_$reason"
    }

    internal fun extractTraceSummary(bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        val text = if (looksLikeText(bytes)) {
            String(bytes, Charsets.UTF_8).trim()
        } else {
            parseTombstoneProto(bytes) ?: extractPrintableTombstoneStrings(bytes)
        }
        if (text.isBlank()) return null
        return TraceRedaction.redactFreeText(text, maxChars = MAX_TRACE_CHARS)
    }

    /**
     * Decodes Android 12+ `system/core/debuggerd/proto/tombstone.proto` directly from wire bytes
     * without external protobuf dependencies so the crashing thread (`threads[tid]`), signal info,
     * abort message, and causes are surfaced first instead of being drowned by idle threads.
     */
    private fun parseTombstoneProto(bytes: ByteArray): String? {
        var pid = 0L
        var tid = 0L
        var fingerprint = ""
        var signalName = ""
        var signalCode = ""
        var faultAddr: Long? = null
        var abortMessage = ""
        val causes = ArrayList<String>()
        var crashingThread: DecodedThread? = null
        var mainThread: DecodedThread? = null

        val valid = readProtoMessage(bytes, 0, bytes.size) { fieldNum, wireType, start, end, varint ->
            when {
                fieldNum == 2 && wireType == 2 -> fingerprint = utf8(bytes, start, end)
                fieldNum == 5 && wireType == 0 -> pid = varint
                fieldNum == 6 && wireType == 0 -> tid = varint
                fieldNum == 10 && wireType == 2 -> {
                    var hasFault = false
                    var addr = 0L
                    readProtoMessage(bytes, start, end) { sf, sw, ss, se, sv ->
                        when {
                            sf == 2 && sw == 2 -> signalName = utf8(bytes, ss, se)
                            sf == 4 && sw == 2 -> signalCode = utf8(bytes, ss, se)
                            sf == 8 && sw == 0 -> hasFault = sv != 0L
                            sf == 9 && sw == 0 -> addr = sv
                        }
                    }
                    if (hasFault) faultAddr = addr
                }
                fieldNum == 14 && wireType == 2 -> abortMessage = utf8(bytes, start, end)
                fieldNum == 15 && wireType == 2 -> {
                    readProtoMessage(bytes, start, end) { cf, cw, cs, ce, _ ->
                        if (cf == 1 && cw == 2) {
                            val cause = utf8(bytes, cs, ce).trim()
                            if (cause.isNotEmpty()) causes += cause
                        }
                    }
                }
                fieldNum == 16 && wireType == 2 -> {
                    var key = -1L
                    var tStart = -1
                    var tEnd = -1
                    readProtoMessage(bytes, start, end) { mf, mw, ms, me, mv ->
                        if (mf == 1 && mw == 0) key = mv
                        else if (mf == 2 && mw == 2) {
                            tStart = ms
                            tEnd = me
                        }
                    }
                    if (tStart >= 0 && (key == tid || (pid > 0L && key == pid))) {
                        val decoded = decodeThread(bytes, tStart, tEnd, key)
                        if (key == tid) crashingThread = decoded
                        if (pid > 0L && key == pid) mainThread = decoded
                    }
                }
            }
        }

        if (!valid) return null
        if (signalName.isBlank() && abortMessage.isBlank() && crashingThread == null) return null

        return buildString {
            append("[native tombstone]\n")
            if (fingerprint.isNotBlank()) append("build: ").append(fingerprint).append('\n')
            if (pid > 0L || tid > 0L) append("pid=").append(pid).append(" tid=").append(tid).append('\n')
            if (signalName.isNotBlank()) {
                append("signal: ").append(signalName)
                if (signalCode.isNotBlank()) append(" (").append(signalCode).append(')')
                faultAddr?.let { append(" fault=0x").append(it.toULong().toString(16)) }
                append('\n')
            }
            if (abortMessage.isNotBlank()) append("abort: ").append(abortMessage).append('\n')
            for (cause in causes) {
                append("cause: ").append(cause).append('\n')
            }
            crashingThread?.let { t ->
                append("crashing thread: ").append(t.name.ifBlank { "tid=${t.id}" })
                    .append(" (tid=").append(t.id).append(")\n")
                t.frames.take(40).forEachIndexed { idx, frame ->
                    append("  #").append(idx.toString().padStart(2, '0')).append(' ').append(frame).append('\n')
                }
            }
            val main = mainThread
            if (main != null && main.id != crashingThread?.id && main.frames.isNotEmpty()) {
                append("main thread: ").append(main.name.ifBlank { "main" })
                    .append(" (tid=").append(main.id).append(")\n")
                main.frames.take(20).forEachIndexed { idx, frame ->
                    append("  #").append(idx.toString().padStart(2, '0')).append(' ').append(frame).append('\n')
                }
            }
        }.trimEnd()
    }

    private data class DecodedThread(val id: Long, val name: String, val frames: List<String>)

    private fun decodeThread(bytes: ByteArray, start: Int, end: Int, fallbackId: Long): DecodedThread {
        var id = fallbackId
        var name = ""
        val frames = ArrayList<String>()
        readProtoMessage(bytes, start, end) { tf, tw, ts, te, tv ->
            when {
                tf == 1 && tw == 0 -> id = tv
                tf == 2 && tw == 2 -> name = utf8(bytes, ts, te)
                tf == 4 && tw == 2 && frames.size < 48 -> {
                    var relPc = 0L
                    var func = ""
                    var funcOff = 0L
                    var file = ""
                    readProtoMessage(bytes, ts, te) { ff, fw, fs, fe, fv ->
                        when {
                            ff == 1 && fw == 0 -> relPc = fv
                            ff == 4 && fw == 2 -> func = utf8(bytes, fs, fe)
                            ff == 5 && fw == 0 -> funcOff = fv
                            ff == 6 && fw == 2 -> file = utf8(bytes, fs, fe)
                        }
                    }
                    val pcHex = relPc.toULong().toString(16).padStart(16, '0')
                    val symbol = if (func.isNotBlank()) " ($func+$funcOff)" else ""
                    frames += "pc $pcHex ${file.ifBlank { "<unknown>" }}$symbol"
                }
            }
        }
        return DecodedThread(id = id, name = name, frames = frames)
    }

    private inline fun readProtoMessage(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onField: (fieldNum: Int, wireType: Int, sliceStart: Int, sliceEnd: Int, varint: Long) -> Unit,
    ): Boolean {
        var pos = start
        while (pos < end) {
            val tag = readVarint(bytes, pos, end) ?: return false
            val tagVal = tag.first
            pos = tag.second
            val fieldNum = (tagVal ushr 3).toInt()
            val wireType = (tagVal and 0x7L).toInt()
            if (fieldNum <= 0) return false
            when (wireType) {
                0 -> {
                    val v = readVarint(bytes, pos, end) ?: return false
                    pos = v.second
                    onField(fieldNum, 0, pos, pos, v.first)
                }
                1 -> {
                    if (pos + 8 > end) return false
                    val s = pos
                    pos += 8
                    onField(fieldNum, 1, s, pos, 0L)
                }
                2 -> {
                    val lenPair = readVarint(bytes, pos, end) ?: return false
                    val len = lenPair.first
                    pos = lenPair.second
                    if (len < 0L || len > (end - pos).toLong()) return false
                    val s = pos
                    pos += len.toInt()
                    onField(fieldNum, 2, s, pos, 0L)
                }
                5 -> {
                    if (pos + 4 > end) return false
                    val s = pos
                    pos += 4
                    onField(fieldNum, 5, s, pos, 0L)
                }
                else -> return false
            }
        }
        return true
    }

    private fun readVarint(bytes: ByteArray, start: Int, end: Int): Pair<Long, Int>? {
        var pos = start
        var result = 0L
        var shift = 0
        while (pos < end && shift < 64) {
            val b = bytes[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to pos
            shift += 7
        }
        return null
    }

    private fun utf8(bytes: ByteArray, start: Int, end: Int): String =
        if (end > start) String(bytes, start, end - start, Charsets.UTF_8) else ""

    private fun looksLikeText(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 512)
        var control = 0
        for (i in 0 until sampleLen) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0 || (b < 0x20 && b != '\n'.code && b != '\r'.code && b != '\t'.code)) {
                control++
            }
        }
        return control * 10 <= sampleLen
    }

    /**
     * Android 12+ `REASON_CRASH_NATIVE` returns a serialized `Tombstone` protobuf stream.
     * Extract readable UTF-8/ASCII symbol, library, signal and abort-message runs without dumping
     * raw binary framing into log files.
     */
    private fun extractPrintableTombstoneStrings(bytes: ByteArray): String {
        val runs = LinkedHashSet<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.length >= 4) {
                val s = current.toString().trim()
                if (s.length >= 4 && s.any { it.isLetter() }) {
                    runs += s
                }
            }
            current.setLength(0)
        }
        for (byte in bytes) {
            val c = byte.toInt() and 0xFF
            if (c in 0x20..0x7E) {
                current.append(c.toChar())
            } else {
                flush()
            }
        }
        flush()
        if (runs.isEmpty()) return ""
        return buildString {
            append("[native tombstone strings]\n")
            for (run in runs) {
                if (length + run.length + 1 > MAX_TRACE_CHARS) break
                append(run).append('\n')
            }
        }.trimEnd()
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val n = stream.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
