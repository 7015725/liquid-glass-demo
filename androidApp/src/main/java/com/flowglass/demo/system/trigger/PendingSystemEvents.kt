package com.flowglass.demo.system.trigger

import android.content.Context
import android.content.Intent
import com.flowglass.demo.xposed.SystemHookProtocol
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded, crash-safe queue for system-hook events whose foreground-service start was rejected.
 *
 * Android 12+ may refuse [TriggerService.start] while the app is in the background. Dropping the
 * event makes the rule silently miss a real transition, so keep the newest [MAX] events and replay
 * them the next time the service is allowed to start (app foreground, boot, alarm).
 *
 * One event is one file, written through a temporary file and an atomic rename. Broadcast, binder
 * and service threads therefore never share a read-modify-write window, and a later process sees
 * every event a previous process committed. Each record keeps the event occurrence time and the
 * enqueue time separately; replay is ordered by occurrence time, never by enqueue or processing
 * time.
 */
internal object PendingSystemEvents {
    private const val DIR = "pending_system_events"
    private const val LEGACY_PREFS = "pending_system_events"
    private const val LEGACY_KEY = "queue"
    private const val SUFFIX = ".json"
    private const val TEMP_SUFFIX = ".tmp"
    private const val BAD_SUFFIX = ".bad"
    private const val VERSION = 2

    internal const val MAX = 32

    /** Records written before the generation field existed: never trusted for windowing. */
    internal const val LEGACY_EPOCH = -2L

    /**
     * Explicit replay freshness bound. An event whose occurrence time is older than this when the
     * queue is drained is expired, counted in [DrainResult.expired] and deleted. A record without
     * an occurrence time gets the enqueue time when it is written, never an implicit drop.
     */
    internal const val MAX_REPLAY_AGE_MS = 15 * 60_000L

    private val sequence = AtomicLong(0)

    internal data class PendingEvent(
        val intent: Intent,
        val occurredAtEpochMs: Long,
        val enqueuedAtEpochMs: Long,
        val clockEpoch: Long = LEGACY_EPOCH,
    )

    internal data class DrainResult(
        val events: List<PendingEvent> = emptyList(),
        val expired: Int = 0,
        val invalid: Int = 0,
    )

    fun enqueue(
        context: Context,
        intent: Intent,
        occurredAtEpochMs: Long = intent.occurredAtOrZero().takeIf { it > 0L }
            ?: System.currentTimeMillis(),
        enqueuedAtEpochMs: Long = System.currentTimeMillis(),
        clockEpoch: Long = com.flowglass.demo.system.ClockEpoch.observe(context),
    ) {
        val dir = directory(context)
        dir.mkdirs()
        migrateLegacy(context, dir, enqueuedAtEpochMs)
        write(dir, intent, occurredAtEpochMs, enqueuedAtEpochMs, clockEpoch)
        prune(dir)
    }

    fun isNotEmpty(context: Context): Boolean {
        val dir = directory(context)
        migrateLegacy(context, dir, System.currentTimeMillis())
        return eventFiles(dir).isNotEmpty()
    }

    /** Removes and returns the queued intents in occurrence order (legacy callers). */
    fun drain(context: Context): List<Intent> = drainEvents(context).events.map { it.intent }

    /**
     * Removes and returns queued events ordered by occurrence time. Expired and malformed records
     * are removed too, but are reported so the service can record a visible drop instead of
     * pretending the queue was empty.
     */
    fun drainEvents(
        context: Context,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): DrainResult {
        val dir = directory(context)
        migrateLegacy(context, dir, nowEpochMs)
        var invalid = 0
        val parsed = mutableListOf<Pair<File, PendingEvent>>()
        for (file in eventFiles(dir)) {
            val event = runCatching {
                decode(file.readText(Charsets.UTF_8), file.lastModified())
            }.getOrNull()
            if (event == null) {
                invalid += 1
                // Keep the bytes for post-mortem instead of deleting evidence.
                runCatching { file.renameTo(File(dir, file.name.removeSuffix(SUFFIX) + BAD_SUFFIX)) }
            } else {
                parsed += file to event
            }
        }
        val ordered = parsed.sortedWith(
            compareBy(
                { it.second.occurredAtEpochMs <= 0L },
                { it.second.occurredAtEpochMs },
                { it.second.enqueuedAtEpochMs },
                { it.first.name },
            ),
        )
        val events = mutableListOf<PendingEvent>()
        var expired = 0
        for ((file, event) in ordered) {
            val tooOld = event.occurredAtEpochMs > 0L &&
                nowEpochMs - event.occurredAtEpochMs > MAX_REPLAY_AGE_MS
            if (tooOld) expired += 1 else events += event
            // A failed delete leaves the record for the next drain: replay is at-least-once and
            // the occurrence-time debounce collapses an accidental duplicate.
            file.delete()
        }
        return DrainResult(events = events, expired = expired, invalid = invalid)
    }

    /** Test/repair hook: drop the whole queue and the pre-file-per-event legacy array. */
    internal fun clear(context: Context) {
        directory(context).deleteRecursively()
        context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            .edit().remove(LEGACY_KEY).commit()
    }

    private fun write(
        dir: File,
        intent: Intent,
        occurredAt: Long,
        enqueuedAt: Long,
        clockEpoch: Long,
    ) {
        val effectiveOccurredAt = occurredAt.takeIf { it > 0L } ?: enqueuedAt
        val json = encode(intent)
            .put("v", VERSION)
            .put("occurredAt", effectiveOccurredAt)
            .put("enqueuedAt", enqueuedAt)
            .put("clockEpoch", clockEpoch)
        val name = java.lang.String.format(
            java.util.Locale.US,
            "%019d-%019d-%010d-%s%s",
            effectiveOccurredAt,
            enqueuedAt,
            sequence.incrementAndGet(),
            UUID.randomUUID(),
            SUFFIX,
        )
        val target = File(dir, name)
        val temp = File(dir, name + TEMP_SUFFIX)
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        temp.outputStream().use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }
        if (!temp.renameTo(target)) {
            // renameTo can fail on unusual filesystems; fall back to a direct write so the event
            // is not lost, then remove the temporary file.
            target.writeBytes(bytes)
            temp.delete()
        }
    }

    private fun prune(dir: File) {
        val files = eventFiles(dir)
        if (files.size <= MAX) return
        val ordered = files
            .map { file -> file to metaOf(file) }
            .sortedWith(compareBy({ it.second.first }, { it.second.second }, { it.first.name }))
            .map { it.first }
        ordered.take(files.size - MAX).forEach { it.delete() }
    }

    private fun eventFiles(dir: File): List<File> =
        dir.listFiles { file -> file.isFile && file.name.endsWith(SUFFIX) }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun metaOf(file: File): Pair<Long, Long> = runCatching {
        val json = JSONObject(file.readText(Charsets.UTF_8))
        json.optLong("occurredAt", 0L) to json.optLong("enqueuedAt", file.lastModified())
    }.getOrDefault(0L to file.lastModified())

    /**
     * Converts the old shared-preferences array once. Old records only had the intent `time`
     * extra; records without one keep an unknown occurrence time and are replayed last rather
     * than being dropped silently.
     */
    @Synchronized
    private fun migrateLegacy(context: Context, dir: File, nowEpochMs: Long) {
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(LEGACY_KEY, null) ?: return
        // drainEvents/isNotEmpty can be the first caller after process start; the queue directory
        // may not exist yet, and write() must not fail the migration silently.
        dir.mkdirs()
        val queue = runCatching { JSONArray(raw) }.getOrNull()
        var migrated = true
        if (queue != null) {
            for (index in 0 until queue.length()) {
                val entry = queue.optJSONObject(index) ?: continue
                val intent = runCatching { decodeIntent(entry) }.getOrNull() ?: continue
                val occurredAt = intent.getLongExtra(SystemHookProtocol.EXTRA_TIME, 0L)
                    .takeIf { it > 0L } ?: nowEpochMs
                migrated = runCatching { write(dir, intent, occurredAt, nowEpochMs, LEGACY_EPOCH) }.isSuccess && migrated
            }
        }
        // Only clear the old array after every entry is safely on disk; otherwise keep it for the
        // next drain instead of losing the remainder.
        if (migrated) prefs.edit().remove(LEGACY_KEY).commit()
        prune(dir)
    }

    private fun encode(intent: Intent): JSONObject {
        val extras = JSONObject()
        intent.extras?.keySet()?.forEach { key ->
            when (val value = intent.extras?.get(key)) {
                is String -> extras.put(key, JSONObject().put("t", "s").put("v", value))
                is Int -> extras.put(key, JSONObject().put("t", "i").put("v", value))
                is Long -> extras.put(key, JSONObject().put("t", "l").put("v", value))
                is Boolean -> extras.put(key, JSONObject().put("t", "b").put("v", value))
            }
        }
        return JSONObject().put("action", intent.action ?: "").put("extras", extras)
    }

    private fun decode(raw: String, fallbackEnqueuedAt: Long): PendingEvent {
        val json = JSONObject(raw)
        val intent = decodeIntent(json)
        val version = json.optInt("v", 1)
        val occurredAt = if (version >= 2) {
            json.optLong("occurredAt", 0L)
        } else {
            intent.getLongExtra(SystemHookProtocol.EXTRA_TIME, 0L)
        }
        val enqueuedAt = if (version >= 2) {
            json.optLong("enqueuedAt", fallbackEnqueuedAt)
        } else {
            fallbackEnqueuedAt
        }
        val epoch = json.optLong("clockEpoch", LEGACY_EPOCH)
            .let { if (it < 0L) LEGACY_EPOCH else it }
        return PendingEvent(intent, occurredAt, enqueuedAt, epoch)
    }

    private fun decodeIntent(json: JSONObject): Intent {
        val intent = Intent().setAction(json.getString("action"))
        val extras = json.getJSONObject("extras")
        for (key in extras.keys()) {
            val entry = extras.getJSONObject(key)
            when (entry.getString("t")) {
                "s" -> intent.putExtra(key, entry.getString("v"))
                "i" -> intent.putExtra(key, entry.getInt("v"))
                "l" -> intent.putExtra(key, entry.getLong("v"))
                "b" -> intent.putExtra(key, entry.getBoolean("v"))
            }
        }
        return intent
    }

    private fun Intent.occurredAtOrZero(): Long =
        getLongExtra(SystemHookProtocol.EXTRA_TIME, 0L)

    private fun directory(context: Context): File = File(context.noBackupFilesDir, DIR)
}
