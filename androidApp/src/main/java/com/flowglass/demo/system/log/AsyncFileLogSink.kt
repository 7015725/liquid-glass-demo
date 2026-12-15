package com.flowglass.demo.system.log

import android.util.Log
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class AsyncFileLogSink(
    private val dir: File,
    val channel: DiagnosticChannel,
    private val retentionDaysProvider: () -> Int = { channel.defaultRetentionDays },
    private val maxFileBytes: Long = channel.maxFileBytes,
    private val maxDirBytes: Long = channel.maxDirBytes,
    private val queueCapacity: Int = DEFAULT_QUEUE_CAPACITY,
    private val flushBatchSize: Int = DEFAULT_FLUSH_BATCH_SIZE,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: TimeZone = TimeZone.getDefault(),
    private val appVersion: String = "unknown",
    private val fallbackLog: (String, Throwable?) -> Unit = { msg, err ->
        if (err != null) Log.w(TAG, msg, err) else Log.w(TAG, msg)
    },
    private val beforeWriteHook: ((DiagnosticRecord) -> Unit)? = null,
) : Closeable {
    private sealed interface QueueItem {
        data class Record(val value: DiagnosticRecord) : QueueItem
        data class Flush(val latch: CountDownLatch) : QueueItem
        data class Clear(val latch: CountDownLatch) : QueueItem
        data class Trim(val latch: CountDownLatch) : QueueItem
        data object Shutdown : QueueItem
    }

    private val lock = Object()
    private val queue = ArrayDeque<QueueItem>(queueCapacity.coerceAtMost(256))
    private var recordCountInQueue = 0
    private val dropped = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    private var currentDateKey: String? = null
    private var currentFile: File? = null
    private var currentBytes: Long = 0L
    private var writer: OutputStreamWriter? = null
    private var unflushedCount = 0
    private var lastFlushMs = 0L
    private var lastPruneMs = 0L

    private val worker = Thread(::runLoop, "flowglass-log-${channel.id}").apply {
        isDaemon = true
        start()
    }

    fun print(record: DiagnosticRecord) {
        if (closed.get()) return
        synchronized(lock) {
            if (closed.get()) return
            while (recordCountInQueue >= queueCapacity) {
                val oldestIdx = queue.indexOfFirst { it is QueueItem.Record }
                if (oldestIdx < 0) break
                queue.removeAt(oldestIdx)
                recordCountInQueue--
                dropped.incrementAndGet()
            }
            queue.addLast(QueueItem.Record(record))
            recordCountInQueue++
            lock.notifyAll()
        }
    }

    fun droppedCount(): Long = dropped.get()

    fun flush(timeoutMs: Long = 2_000L): Boolean {
        if (closed.get()) return false
        val latch = CountDownLatch(1)
        synchronized(lock) {
            if (closed.get()) return false
            queue.addLast(QueueItem.Flush(latch))
            lock.notifyAll()
        }
        return runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    fun clear(timeoutMs: Long = 2_000L): Boolean {
        if (closed.get()) return false
        val latch = CountDownLatch(1)
        synchronized(lock) {
            if (closed.get()) return false
            queue.removeAll { it is QueueItem.Record }
            recordCountInQueue = 0
            queue.addLast(QueueItem.Clear(latch))
            lock.notifyAll()
        }
        return runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    fun trimNow(timeoutMs: Long = 2_000L): Boolean {
        if (closed.get()) return false
        val latch = CountDownLatch(1)
        synchronized(lock) {
            if (closed.get()) return false
            queue.addLast(QueueItem.Trim(latch))
            lock.notifyAll()
        }
        return runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    fun activeLogFile(): File {
        val dateKey = formatDate(clock())
        return File(dir, "$dateKey.log")
    }

    fun listLogFiles(): List<File> =
        dir.listFiles { file ->
            file.isFile && (file.name.endsWith(".log") || file.name.endsWith(".log.bak"))
        }?.sortedByDescending { it.name }.orEmpty()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) {
            queue.addLast(QueueItem.Shutdown)
            lock.notifyAll()
        }
        runCatching { worker.join(2_000L) }
    }

    private fun runLoop() {
        while (true) {
            val item = takeNextItem()
            if (item == null) {
                flushIfIntervalElapsed()
                continue
            }
            if (item is QueueItem.Shutdown) {
                runCatching { closeWriter() }
                releaseAllControlLatches()
                return
            }
            try {
                handleItem(item)
            } catch (t: Throwable) {
                fallbackLog("Log worker caught failure on channel=${channel.id}", t)
                runCatching { closeWriter() }
                if (item is QueueItem.Flush) item.latch.countDown()
                if (item is QueueItem.Clear) item.latch.countDown()
                if (item is QueueItem.Trim) item.latch.countDown()
            }
        }
    }

    private fun takeNextItem(): QueueItem? = synchronized(lock) {
        if (queue.isEmpty()) {
            val waitMs = if (unflushedCount > 0) flushIntervalMs else 0L
            try {
                if (waitMs > 0L) lock.wait(waitMs) else lock.wait()
            } catch (_: InterruptedException) {
                // Continue loop and check shutdown flag.
            }
        }
        val next = queue.removeFirstOrNull()
        if (next is QueueItem.Record) {
            recordCountInQueue = (recordCountInQueue - 1).coerceAtLeast(0)
        }
        next
    }

    private fun releaseAllControlLatches() {
        synchronized(lock) {
            for (item in queue) {
                when (item) {
                    is QueueItem.Flush -> item.latch.countDown()
                    is QueueItem.Clear -> item.latch.countDown()
                    is QueueItem.Trim -> item.latch.countDown()
                    else -> Unit
                }
            }
            queue.clear()
            recordCountInQueue = 0
        }
    }

    private fun handleItem(item: QueueItem) {
        when (item) {
            is QueueItem.Record -> writeRecord(item.value)
            is QueueItem.Flush -> {
                flushWriter()
                item.latch.countDown()
            }
            is QueueItem.Clear -> {
                performClear()
                item.latch.countDown()
            }
            is QueueItem.Trim -> {
                flushWriter()
                pruneFiles(force = true)
                item.latch.countDown()
            }
            QueueItem.Shutdown -> Unit
        }
    }

    private fun writeRecord(record: DiagnosticRecord) {
        beforeWriteHook?.invoke(record)
        val now = record.atEpochMs.takeIf { it > 0L } ?: clock()
        val dateKey = formatDate(now)
        val line = DiagnosticLogFormatter.format(record, zone) + "\n"
        val lineBytes = line.toByteArray(Charsets.UTF_8).size.toLong()

        ensureOpenForDate(dateKey, now, headerKind = "session")
        if (currentBytes > 0L && currentBytes + lineBytes > maxFileBytes) {
            rotateCurrentFile(dateKey, now)
        }
        val activeWriter = writer ?: return
        activeWriter.write(line)
        currentBytes += lineBytes
        unflushedCount++

        val shouldFlushNow = record.level.value >= DiagnosticLevel.ERROR.value ||
            unflushedCount >= flushBatchSize ||
            now - lastFlushMs >= flushIntervalMs
        if (shouldFlushNow) {
            flushWriter(now)
        }
        if (now - lastPruneMs >= PRUNE_INTERVAL_MS) {
            pruneFiles(force = false, nowMs = now)
        }
    }

    private fun ensureOpenForDate(dateKey: String, nowMs: Long, headerKind: String) {
        if (writer != null && currentDateKey == dateKey && currentFile?.isFile == true) return
        closeWriter()
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Cannot create log dir: ${dir.absolutePath}")
        }
        val file = File(dir, "$dateKey.log")
        val existed = file.isFile && file.length() > 0L
        val versionChanged = existed && readLastHeaderVersion(file) != appVersion
        val out = OutputStreamWriter(BufferedOutputStream(FileOutputStream(file, true), 8_192), Charsets.UTF_8)
        writer = out
        currentFile = file
        currentDateKey = dateKey
        currentBytes = if (existed) file.length() else 0L
        if (!existed || versionChanged) {
            val header = formatHeader(headerKind, nowMs)
            out.write(header)
            currentBytes += header.toByteArray(Charsets.UTF_8).size.toLong()
            unflushedCount++
        }
        pruneFiles(force = true, nowMs = nowMs)
    }

    private fun readLastHeaderVersion(file: File): String? = runCatching {
        var lastVersion: String? = null
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.startsWith("===== ") && line.endsWith(" =====")) {
                    val idx = line.indexOf("| version=")
                    if (idx >= 0) {
                        lastVersion = line.substring(idx + "| version=".length, line.length - " =====".length).trim()
                    }
                }
            }
        }
        lastVersion
    }.getOrNull()

    private fun rotateCurrentFile(dateKey: String, nowMs: Long) {
        val file = currentFile ?: return
        closeWriter()
        val bak = File(dir, "$dateKey.log.bak")
        if (bak.exists()) bak.delete()
        if (!file.renameTo(bak)) {
            file.copyTo(bak, overwrite = true)
            file.delete()
        }
        ensureOpenForDate(dateKey, nowMs, headerKind = "rotated")
        pruneFiles(force = true, nowMs = nowMs)
    }

    private fun performClear() {
        val now = clock()
        closeWriter()
        if (!dir.exists()) dir.mkdirs()
        dir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".log") || file.name.endsWith(".log.bak"))) {
                file.delete()
            }
        }
        val dateKey = formatDate(now)
        val file = File(dir, "$dateKey.log")
        val out = OutputStreamWriter(BufferedOutputStream(FileOutputStream(file, false), 8_192), Charsets.UTF_8)
        val header = formatHeader("cleared", now)
        out.write(header)
        out.flush()
        writer = out
        currentFile = file
        currentDateKey = dateKey
        currentBytes = header.toByteArray(Charsets.UTF_8).size.toLong()
        unflushedCount = 0
        lastFlushMs = now
    }

    private fun pruneFiles(force: Boolean, nowMs: Long = clock()) {
        if (!force && nowMs - lastPruneMs < PRUNE_INTERVAL_MS) return
        lastPruneMs = nowMs
        val files = dir.listFiles { file ->
            file.isFile && (file.name.endsWith(".log") || file.name.endsWith(".log.bak"))
        }?.toMutableList() ?: return
        val activePath = currentFile?.absolutePath
        val retentionDays = retentionDaysProvider().coerceAtLeast(1)
        val cutoffMs = nowMs - retentionDays.toLong() * DAY_MS

        val remaining = mutableListOf<File>()
        for (file in files) {
            if (file.absolutePath == activePath) {
                remaining += file
                continue
            }
            val fileDayMs = parseDayPrefixMs(file.name) ?: file.lastModified()
            if (fileDayMs < cutoffMs) {
                file.delete()
            } else {
                remaining += file
            }
        }

        var totalBytes = remaining.sumOf { it.length() }
        if (totalBytes > maxDirBytes) {
            val candidates = remaining
                .filter { it.absolutePath != activePath }
                .sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            for (old in candidates) {
                if (totalBytes <= maxDirBytes) break
                val size = old.length()
                if (old.delete()) {
                    totalBytes -= size
                }
            }
        }
    }

    private fun flushIfIntervalElapsed() {
        if (unflushedCount <= 0) return
        val now = clock()
        if (now - lastFlushMs >= flushIntervalMs) {
            runCatching { flushWriter(now) }
                .onFailure { fallbackLog("Delayed log flush failed on channel=${channel.id}", it) }
        }
    }

    private fun flushWriter(nowMs: Long = clock()) {
        writer?.flush()
        unflushedCount = 0
        lastFlushMs = nowMs
    }

    private fun closeWriter() {
        runCatching { writer?.flush() }
        runCatching { writer?.close() }
        writer = null
        unflushedCount = 0
    }

    private fun formatDate(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(epochMs))

    private fun formatHeader(kind: String, epochMs: Long): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            .apply { timeZone = zone }
            .format(Date(epochMs))
        return "===== $kind $ts | channel=${channel.id} | version=$appVersion =====\n"
    }

    private fun parseDayPrefixMs(name: String): Long? {
        if (name.length < 10) return null
        val prefix = name.substring(0, 10)
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .apply {
                    timeZone = zone
                    isLenient = false
                }
                .parse(prefix)?.time
        }.getOrNull()
    }

    companion object {
        private const val TAG = "FlowGlassLogSink"
        const val DEFAULT_QUEUE_CAPACITY = 4_096
        const val DEFAULT_FLUSH_BATCH_SIZE = 64
        const val DEFAULT_FLUSH_INTERVAL_MS = 500L
        private const val PRUNE_INTERVAL_MS = 60_000L
        private const val DAY_MS = 86_400_000L
    }
}
