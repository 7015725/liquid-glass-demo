package com.flowglass.demo.system.trigger

import com.flowglass.demo.xposed.SystemHookProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * App-process cache of recent system-hook state observed by the LSPosed system/SystemUI hooks.
 * Intentionally memory-only: after a process restart state stays unknown until the hook emits a
 * fresh event, and stale entries fail closed instead of serving outdated guesses.
 */
internal object SystemEventCache {
    private const val PROCESS_TTL_MS = 120_000L
    private const val STATE_TTL_MS = 300_000L

    private data class ProcessEntry(val running: Boolean, val atEpochMs: Long)
    private data class ForegroundEntry(val packageName: String, val userId: Int, val atEpochMs: Long)
    private data class ActivityEntry(val packageName: String, val className: String, val atEpochMs: Long)
    private data class BoolEntry(val value: Boolean, val atEpochMs: Long)
    private data class TileEntry(val state: String, val atEpochMs: Long)

    private val lock = Any()
    private val process = HashMap<String, ProcessEntry>()
    private var foreground: ForegroundEntry? = null
    private var activity: ActivityEntry? = null
    private val audioFocus = HashMap<String, Long>()
    private var audioSeenAt: Long = 0L
    private var imeVisible: BoolEntry? = null
    private var shadeExpanded: BoolEntry? = null
    private val qsTiles = HashMap<String, TileEntry>()

    fun record(
        event: String,
        packageName: String,
        userId: Int,
        atEpochMs: Long = System.currentTimeMillis(),
        activityClass: String? = null,
        payload: String? = null,
    ) {
        synchronized(lock) {
            when (event) {
                SystemHookProtocol.EVENT_PROCESS_STARTED ->
                    process[key(packageName, userId)] = ProcessEntry(true, atEpochMs)
                SystemHookProtocol.EVENT_PROCESS_ENDED,
                SystemHookProtocol.EVENT_APP_CRASH ->
                    process[key(packageName, userId)] = ProcessEntry(false, atEpochMs)
                SystemHookProtocol.EVENT_FOREGROUND ->
                    foreground = ForegroundEntry(packageName, userId, atEpochMs)
                SystemHookProtocol.EVENT_ACTIVITY_STARTED -> {
                    val cls = activityClass?.trim().orEmpty().ifEmpty { extractPayloadField(payload, "activity") }
                    if (cls.isNotEmpty()) activity = ActivityEntry(packageName, cls, atEpochMs)
                }
                SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED -> {
                    audioFocus[packageName] = atEpochMs
                    audioSeenAt = atEpochMs
                }
                SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST -> {
                    audioFocus.remove(packageName)
                    audioSeenAt = atEpochMs
                }
                SystemHookProtocol.EVENT_IME_SHOWN ->
                    imeVisible = BoolEntry(true, atEpochMs)
                SystemHookProtocol.EVENT_IME_HIDDEN ->
                    imeVisible = BoolEntry(false, atEpochMs)
            }
        }
    }

    fun recordForeground(
        packageName: String,
        userId: Int,
        atEpochMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            foreground = ForegroundEntry(packageName, userId, atEpochMs)
        }
    }

    fun recordSystemUi(
        event: String,
        payload: String?,
        atEpochMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            when (event) {
                SystemHookProtocol.EVENT_UI_SHADE -> {
                    val state = parseShadeState(payload) ?: return
                    shadeExpanded = BoolEntry(state, atEpochMs)
                }
                SystemHookProtocol.EVENT_UI_QS_TILE -> {
                    val (tile, state) = parseQsTilePayload(payload) ?: return
                    qsTiles[tile.lowercase()] = TileEntry(state, atEpochMs)
                }
            }
        }
    }

    fun isProcessRunning(
        packageName: String,
        userId: Int,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Boolean? = synchronized(lock) {
        val entry = process[key(packageName, userId)] ?: return null
        if (nowEpochMs - entry.atEpochMs !in 0..PROCESS_TTL_MS) {
            process.remove(key(packageName, userId))
            return null
        }
        entry.running
    }

    fun foregroundApp(nowEpochMs: Long = System.currentTimeMillis()): Pair<String, Int>? = synchronized(lock) {
        val entry = foreground ?: return null
        if (nowEpochMs - entry.atEpochMs !in 0..STATE_TTL_MS) return null
        entry.packageName to entry.userId
    }

    fun currentActivity(nowEpochMs: Long = System.currentTimeMillis()): Pair<String, String>? = synchronized(lock) {
        val entry = activity ?: return null
        if (nowEpochMs - entry.atEpochMs !in 0..STATE_TTL_MS) return null
        entry.packageName to entry.className
    }

    fun audioFocusPackages(nowEpochMs: Long = System.currentTimeMillis()): Set<String>? = synchronized(lock) {
        if (audioSeenAt <= 0L) return null
        audioFocus.entries.removeAll { nowEpochMs - it.value !in 0..STATE_TTL_MS }
        audioFocus.keys.toSet()
    }

    fun isImeVisible(nowEpochMs: Long = System.currentTimeMillis()): Boolean? = synchronized(lock) {
        val entry = imeVisible ?: return null
        if (nowEpochMs - entry.atEpochMs !in 0..STATE_TTL_MS) return null
        entry.value
    }

    fun isNotificationPanelExpanded(nowEpochMs: Long = System.currentTimeMillis()): Boolean? = synchronized(lock) {
        val entry = shadeExpanded ?: return null
        if (nowEpochMs - entry.atEpochMs !in 0..STATE_TTL_MS) return null
        entry.value
    }

    fun qsTileState(tileSpec: String, nowEpochMs: Long = System.currentTimeMillis()): String? = synchronized(lock) {
        val key = tileSpec.trim().lowercase()
        val entry = qsTiles[key]
            ?: qsTiles.entries.firstOrNull { it.key.contains(key) || key.contains(it.key) }?.value
            ?: return null
        if (nowEpochMs - entry.atEpochMs !in 0..STATE_TTL_MS) return null
        entry.state
    }

    fun clear() {
        synchronized(lock) {
            process.clear()
            foreground = null
            activity = null
            audioFocus.clear()
            audioSeenAt = 0L
            imeVisible = null
            shadeExpanded = null
            qsTiles.clear()
        }
    }

    private fun key(packageName: String, userId: Int): String =
        if (userId == 0) packageName else "$packageName@$userId"

    private fun extractPayloadField(payload: String?, field: String): String {
        val text = payload?.trim().orEmpty()
        if (!text.startsWith("{")) return ""
        return runCatching {
            val obj = Json.parseToJsonElement(text) as? JsonObject ?: return ""
            (obj[field] as? JsonPrimitive)?.content.orEmpty()
        }.getOrDefault("")
    }

    private fun parseShadeState(payload: String?): Boolean? {
        val raw = payload?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val state = if (raw.startsWith("{")) {
            extractPayloadField(raw, "state").ifEmpty { extractPayloadField(raw, "expanded") }
        } else {
            raw
        }.lowercase()
        return when (state) {
            "expanded", "open", "opened", "true", "1" -> true
            "collapsed", "closed", "close", "false", "0" -> false
            else -> null
        }
    }

    private fun parseQsTilePayload(payload: String?): Pair<String, String>? {
        val raw = payload?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (raw.startsWith("{")) {
            val tile = extractPayloadField(raw, "tile")
                .ifEmpty { extractPayloadField(raw, "spec") }
                .ifEmpty { extractPayloadField(raw, "label") }
            val state = normalizeTileState(extractPayloadField(raw, "state")) ?: return null
            return if (tile.isNotEmpty()) tile to state else null
        }
        val parts = raw.split('|', ':', '=')
        if (parts.size < 2) return null
        val tile = parts[0].trim()
        val state = normalizeTileState(parts[1].trim()) ?: return null
        return if (tile.isNotEmpty()) tile to state else null
    }

    private fun normalizeTileState(raw: String): String? = when (raw.trim().lowercase()) {
        "active", "on", "2", "true" -> "active"
        "inactive", "off", "1", "false" -> "inactive"
        "unavailable", "0" -> "unavailable"
        else -> null
    }
}
