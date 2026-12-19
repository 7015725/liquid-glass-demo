package com.flowglass.demo.system.exec

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.Root
import com.flowglass.engine.ColorPointSpec
import com.flowglass.engine.ExecutionLayer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Observes torch state across all camera IDs using CameraManager.TorchCallback.
 * Lazily registered on first query or when TriggerService starts.
 */
internal object FlashlightStateTracker {
    private val registered = AtomicBoolean(false)
    private val torchStates = ConcurrentHashMap<String, Boolean>()
    @Volatile private var hasCallbackEvent = false

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torchStates[cameraId] = enabled
            hasCallbackEvent = true
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            torchStates.remove(cameraId)
        }
    }

    fun ensureStarted(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        val manager = runCatching {
            context.applicationContext.getSystemService(CameraManager::class.java)
        }.getOrNull()
        if (manager == null) {
            registered.set(false)
            return
        }
        runCatching {
            manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
        }.onFailure {
            registered.set(false)
        }
    }

    fun isTorchOn(context: Context): Boolean? {
        ensureStarted(context)
        if (!hasCallbackEvent && torchStates.isEmpty()) return null
        return torchStates.values.any { it }
    }
}

internal enum class ScreenPowerEventType {
    INTERACTIVE,
    NON_INTERACTIVE,
    SHUTDOWN,
    STARTUP,
}

internal data class ScreenPowerEvent(
    val type: ScreenPowerEventType,
    val timestampMs: Long,
)

internal data class ScreenOnTimeSnapshot(
    val minutes: Long,
    val fromUsageStats: Boolean,
)

/**
 * Pure calculator over Android UsageStats screen power events (`SCREEN_INTERACTIVE` /
 * `SCREEN_NON_INTERACTIVE` / `DEVICE_SHUTDOWN` / `DEVICE_STARTUP`).
 */
internal object ScreenOnTimeCalculator {
    fun computeTodayDurationMs(
        events: List<ScreenPowerEvent>,
        startOfTodayMs: Long,
        nowEpochMs: Long,
        currentlyInteractive: Boolean,
    ): Long? {
        if (events.isEmpty() || nowEpochMs <= startOfTodayMs) return null
        val sorted = events.sortedBy { it.timestampMs }

        var stateBeforeMidnight: Boolean? = null
        var sawEventBeforeMidnight = false
        for (ev in sorted) {
            if (ev.timestampMs >= startOfTodayMs) break
            sawEventBeforeMidnight = true
            stateBeforeMidnight = when (ev.type) {
                ScreenPowerEventType.INTERACTIVE -> true
                ScreenPowerEventType.NON_INTERACTIVE,
                ScreenPowerEventType.SHUTDOWN -> false
                ScreenPowerEventType.STARTUP -> stateBeforeMidnight
            }
        }

        var activeStart: Long? = if (stateBeforeMidnight == true) startOfTodayMs else null
        var totalMs = 0L
        var sawTodayEvent = false

        for (ev in sorted) {
            if (ev.timestampMs < startOfTodayMs) continue
            if (ev.timestampMs > nowEpochMs) break
            sawTodayEvent = true
            when (ev.type) {
                ScreenPowerEventType.INTERACTIVE -> {
                    if (activeStart == null) activeStart = ev.timestampMs
                }
                ScreenPowerEventType.NON_INTERACTIVE,
                ScreenPowerEventType.SHUTDOWN -> {
                    val start = activeStart
                    if (start != null && ev.timestampMs > start) {
                        totalMs += (ev.timestampMs - start)
                    }
                    activeStart = null
                }
                ScreenPowerEventType.STARTUP -> Unit
            }
        }

        if (!sawTodayEvent && !sawEventBeforeMidnight) return null

        val trailingStart = activeStart
        if (trailingStart != null && nowEpochMs > trailingStart) {
            totalMs += (nowEpochMs - trailingStart)
        } else if (!sawTodayEvent && stateBeforeMidnight == null && currentlyInteractive) {
            return null
        }

        return totalMs.coerceIn(0L, nowEpochMs - startOfTodayMs)
    }
}

/**
 * Computes today's screen-on duration.
 *
 * Prefers system [UsageStatsManager] `SCREEN_INTERACTIVE` / `SCREEN_NON_INTERACTIVE` events when
 * Usage Access is granted (accurate from 00:00 even if Flowglass was installed/restarted later).
 * Falls back to a persisted process-level broadcast tracker with proper midnight rollover and
 * session-start persistence across process restarts.
 */
internal object ScreenOnTimeTracker {
    private const val PREFS = "flowglass_condition_state"
    private const val KEY_DAY = "screen_on_day"
    private const val KEY_ACCUMULATED_MS = "screen_on_accumulated_ms"
    private const val KEY_SESSION_START_MS = "screen_on_session_start_ms"
    private const val LOOKBACK_MS = 24L * 60L * 60L * 1000L

    // Android UsageEvents.Event constants (stable across API 28..37 without requiring compile-time guards).
    private const val EVENT_SCREEN_INTERACTIVE = 15
    private const val EVENT_SCREEN_NON_INTERACTIVE = 16
    private const val EVENT_DEVICE_SHUTDOWN = 26
    private const val EVENT_DEVICE_STARTUP = 27

    private val lock = Any()
    private val started = AtomicBoolean(false)
    private var zone: TimeZone = TimeZone.getDefault()
    private var currentDay: String = ""
    private var accumulatedMs: Long = 0L
    private var sessionStartMs: Long? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val now = System.currentTimeMillis()
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> onScreenOn(context, now)
                Intent.ACTION_SCREEN_OFF -> onScreenOff(context, now)
            }
        }
    }

    fun ensureStarted(context: Context, nowEpochMs: Long = System.currentTimeMillis()) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        val interactive = isCurrentlyInteractive(app)
        val bootEpochMs = (nowEpochMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        synchronized(lock) {
            loadOrRolloverLocked(app, nowEpochMs, bootEpochMs, interactive)
        }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }.onFailure {
            started.set(false)
        }
    }

    fun onScreenOn(context: Context, nowEpochMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val app = context.applicationContext
            loadOrRolloverLocked(app, nowEpochMs, bootEpochMs = 0L, isInteractive = true)
            if (sessionStartMs == null) {
                sessionStartMs = nowEpochMs
                saveLocked(app)
            }
        }
    }

    fun onScreenOff(context: Context, nowEpochMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val app = context.applicationContext
            loadOrRolloverLocked(app, nowEpochMs, bootEpochMs = 0L, isInteractive = true)
            val start = sessionStartMs
            if (start != null && nowEpochMs > start) {
                accumulatedMs += (nowEpochMs - start)
            }
            sessionStartMs = null
            saveLocked(app)
        }
    }

    fun todayDurationMinutes(context: Context, nowEpochMs: Long = System.currentTimeMillis()): Long =
        todaySnapshot(context, nowEpochMs).minutes

    fun currentSessionMinutes(context: Context, nowEpochMs: Long = System.currentTimeMillis()): Long {
        val app = context.applicationContext
        ensureStarted(app, nowEpochMs)
        val interactive = isCurrentlyInteractive(app)
        if (!interactive) return 0L
        val bootEpochMs = (nowEpochMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        return synchronized(lock) {
            loadOrRolloverLocked(app, nowEpochMs, bootEpochMs, isInteractive = true)
            val start = sessionStartMs ?: return@synchronized 0L
            ((nowEpochMs - start).coerceAtLeast(0L) / 60_000L)
        }
    }

    fun todaySnapshot(context: Context, nowEpochMs: Long = System.currentTimeMillis()): ScreenOnTimeSnapshot {
        val app = context.applicationContext
        ensureStarted(app, nowEpochMs)
        val interactive = isCurrentlyInteractive(app)
        val usageMs = queryUsageStatsTodayMs(app, nowEpochMs, interactive)
        if (usageMs != null) {
            return ScreenOnTimeSnapshot(minutes = (usageMs / 60_000L).coerceAtLeast(0L), fromUsageStats = true)
        }
        val bootEpochMs = (nowEpochMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val trackedMinutes = computeTrackedMinutes(app, nowEpochMs, interactive, bootEpochMs)
        return ScreenOnTimeSnapshot(minutes = trackedMinutes, fromUsageStats = false)
    }

    internal fun trackedMinutesForTest(
        context: Context,
        nowEpochMs: Long,
        isInteractive: Boolean = false,
        bootEpochMs: Long = 0L,
    ): Long = computeTrackedMinutes(context.applicationContext, nowEpochMs, isInteractive, bootEpochMs)

    internal fun resetForTest(context: Context, testZone: TimeZone = TimeZone.getDefault()) {
        synchronized(lock) {
            zone = testZone
            currentDay = ""
            accumulatedMs = 0L
            sessionStartMs = null
            started.set(false)
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    internal fun resetMemoryOnlyForTest(testZone: TimeZone = TimeZone.getDefault()) {
        synchronized(lock) {
            zone = testZone
            currentDay = ""
            accumulatedMs = 0L
            sessionStartMs = null
            started.set(false)
        }
    }

    private fun computeTrackedMinutes(
        app: Context,
        nowEpochMs: Long,
        isInteractive: Boolean,
        bootEpochMs: Long,
    ): Long = synchronized(lock) {
        loadOrRolloverLocked(app, nowEpochMs, bootEpochMs, isInteractive)
        val live = sessionStartMs?.let { start ->
            if (nowEpochMs > start) nowEpochMs - start else 0L
        } ?: 0L
        val maxPossible = (nowEpochMs - startOfDayMs(nowEpochMs)).coerceAtLeast(0L)
        val total = (accumulatedMs + live).coerceIn(0L, maxPossible)
        (total / 60_000L).coerceAtLeast(0L)
    }

    private fun queryUsageStatsTodayMs(
        app: Context,
        nowEpochMs: Long,
        currentlyInteractive: Boolean,
    ): Long? {
        if (!Perms.hasUsageAccess(app)) return null
        val usm = app.getSystemService(UsageStatsManager::class.java) ?: return null
        val startOfToday = startOfDayMs(nowEpochMs)
        val queryStart = (startOfToday - LOOKBACK_MS).coerceAtLeast(0L)
        return runCatching {
            val usageEvents = usm.queryEvents(queryStart, nowEpochMs) ?: return@runCatching null
            val list = mutableListOf<ScreenPowerEvent>()
            val holder = UsageEvents.Event()
            while (usageEvents.hasNextEvent()) {
                usageEvents.getNextEvent(holder)
                val mapped = when (holder.eventType) {
                    EVENT_SCREEN_INTERACTIVE -> ScreenPowerEventType.INTERACTIVE
                    EVENT_SCREEN_NON_INTERACTIVE -> ScreenPowerEventType.NON_INTERACTIVE
                    EVENT_DEVICE_SHUTDOWN -> ScreenPowerEventType.SHUTDOWN
                    EVENT_DEVICE_STARTUP -> ScreenPowerEventType.STARTUP
                    else -> null
                } ?: continue
                list += ScreenPowerEvent(mapped, holder.timeStamp)
            }
            ScreenOnTimeCalculator.computeTodayDurationMs(
                events = list,
                startOfTodayMs = startOfToday,
                nowEpochMs = nowEpochMs,
                currentlyInteractive = currentlyInteractive,
            )
        }.getOrNull()
    }

    private fun isCurrentlyInteractive(app: Context): Boolean = runCatching {
        app.getSystemService(PowerManager::class.java)?.isInteractive == true
    }.getOrDefault(false)

    private fun loadOrRolloverLocked(
        context: Context,
        nowEpochMs: Long,
        bootEpochMs: Long,
        isInteractive: Boolean,
    ) {
        val day = dayKey(nowEpochMs)
        val dayStart = startOfDayMs(nowEpochMs)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (currentDay.isEmpty()) {
            val savedDay = prefs.getString(KEY_DAY, "").orEmpty()
            val savedSession = prefs.getLong(KEY_SESSION_START_MS, -1L).takeIf { it > 0L }
            if (savedDay == day) {
                currentDay = day
                accumulatedMs = prefs.getLong(KEY_ACCUMULATED_MS, 0L).coerceAtLeast(0L)
                sessionStartMs = when {
                    savedSession != null && isInteractive && savedSession <= nowEpochMs ->
                        maxOf(savedSession, dayStart, bootEpochMs)
                    isInteractive -> nowEpochMs
                    else -> null
                }
            } else {
                currentDay = day
                accumulatedMs = 0L
                sessionStartMs = when {
                    savedSession != null && isInteractive && savedSession <= nowEpochMs ->
                        maxOf(dayStart, bootEpochMs)
                    isInteractive -> nowEpochMs
                    else -> null
                }
                saveLocked(context)
            }
            return
        }
        if (currentDay != day) {
            currentDay = day
            accumulatedMs = 0L
            if (sessionStartMs != null) {
                sessionStartMs = dayStart.coerceAtMost(nowEpochMs)
            }
            saveLocked(context)
        }
    }

    private fun saveLocked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DAY, currentDay)
            .putLong(KEY_ACCUMULATED_MS, accumulatedMs)
            .putLong(KEY_SESSION_START_MS, sessionStartMs ?: -1L)
            .apply()
    }

    private fun dayKey(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(epochMs))

    private fun startOfDayMs(epochMs: Long): Long = Calendar.getInstance(zone).apply {
        timeInMillis = epochMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

/** Lightweight persisted counter for `condition.trigger_count`. */
internal object ConditionCounterStore {
    private const val PREFS = "flowglass_condition_counters"
    private val lock = Any()

    fun incrementAndRead(context: Context, counterKey: String, periodKey: String): Long = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val periodPrefKey = "p:$counterKey"
        val countPrefKey = "c:$counterKey"
        val lastPeriod = prefs.getString(periodPrefKey, null)
        val next = if (lastPeriod == periodKey) {
            prefs.getLong(countPrefKey, 0L) + 1L
        } else {
            1L
        }
        prefs.edit()
            .putString(periodPrefKey, periodKey)
            .putLong(countPrefKey, next)
            .apply()
        next
    }

    fun read(context: Context, counterKey: String, periodKey: String): Long = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastPeriod = prefs.getString("p:$counterKey", null)
        if (lastPeriod == periodKey) prefs.getLong("c:$counterKey", 0L) else 0L
    }
}

/**
 * Samples screen pixels for `condition.screen_color_match`.
 * Prefers Root (`screencap -p`) when available, otherwise falls back to Android 11+
 * [FlowAccessibilityService.capturePixelRgb].
 */
internal object ScreenColorSampler {
    fun matches(
        context: Context,
        points: List<ColorPointSpec>,
        tolerance: Int,
        matchAll: Boolean,
        layer: ExecutionLayer?,
    ): Boolean? {
        if (points.isEmpty()) return false
        val pixels = when (layer) {
            ExecutionLayer.ROOT -> sampleViaRoot(context, points)
            ExecutionLayer.NORMAL -> FlowAccessibilityService.instance?.capturePixelRgb(points)
            else -> sampleViaRoot(context, points)
                ?: FlowAccessibilityService.instance?.capturePixelRgb(points)
        } ?: return null

        fun pointMatches(index: Int): Boolean {
            val rgb = pixels[index]
            if (rgb < 0) return false
            return ColorPointSpec.colorMatches(rgb, points[index].rgb, tolerance)
        }
        return if (matchAll) {
            points.indices.all(::pointMatches)
        } else {
            points.indices.any(::pointMatches)
        }
    }

    private fun sampleViaRoot(context: Context, points: List<ColorPointSpec>): IntArray? {
        val root = runCatching {
            kotlinx.coroutines.runBlocking { Root.check(request = false) }
        }.getOrNull() ?: return null
        if (!root.granted) return null
        val fast = runCatching {
            kotlinx.coroutines.runBlocking {
                com.flowglass.demo.system.privileged.PrivilegedDaemons.captureScreen(
                    root = root,
                    format = com.flowglass.demo.system.privileged.CaptureFormat.RAW_RGBA,
                    timeoutMs = 5_000L,
                )
            }
        }.getOrNull()
        val frame = (fast as? com.flowglass.demo.system.privileged.PrivilegedResult.Ok)?.value
        if (frame != null && frame.bytes.size >= frame.width * frame.height * 4) {
            return IntArray(points.size) { index ->
                val p = points[index]
                if (p.x in 0 until frame.width && p.y in 0 until frame.height) {
                    val i = (p.y * frame.width + p.x) * 4
                    val r = frame.bytes[i].toInt() and 0xFF
                    val g = frame.bytes[i + 1].toInt() and 0xFF
                    val b = frame.bytes[i + 2].toInt() and 0xFF
                    (r shl 16) or (g shl 8) or b
                } else {
                    -1
                }
            }
        }
        val file = File(context.cacheDir, "fg_cond_cap_${System.nanoTime()}.png")
        return try {
            val path = file.absolutePath.replace("'", "'\\''")
            val cacheDir = context.cacheDir.absolutePath.replace("'", "'\\''")
            val result = kotlinx.coroutines.runBlocking {
                RootSessions.run(
                    root,
                    "screencap -p '$path' && (chown $(stat -c %u:%g '$cacheDir') '$path' 2>/dev/null && chmod 600 '$path' || chmod 644 '$path')",
                    timeoutMs = 5_000,
                    outputLimit = 4 * 1024,
                )
            }
            if (result.timedOut || !file.exists() || file.length() <= 0L) return null
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            try {
                IntArray(points.size) { index ->
                    val p = points[index]
                    if (p.x in 0 until bitmap.width && p.y in 0 until bitmap.height) {
                        bitmap.getPixel(p.x, p.y) and 0x00FFFFFF
                    } else -1
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { file.delete() }
        }
    }
}

/**
 * Bounded BLE scan for `condition.bluetooth_nearby`.
 * Strictly stops scanning on first match or timeout to avoid battery drain.
 */
internal object BluetoothNearbyScanner {
    @Suppress("MissingPermission")
    fun isNearby(
        context: Context,
        namePattern: String,
        address: String,
        matchMode: String,
        timeoutSeconds: Int,
    ): Boolean? {
        val app = context.applicationContext
        val hasScanPerm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(app, android.Manifest.permission.BLUETOOTH_SCAN) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(app, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (!hasScanPerm) return null

        val manager = runCatching {
            app.getSystemService(android.bluetooth.BluetoothManager::class.java)
        }.getOrNull() ?: return null
        val adapter = manager.adapter ?: return null
        if (!adapter.isEnabled) return false
        val scanner = adapter.bluetoothLeScanner ?: return null

        val compiledRegex = if (matchMode == "regex" && namePattern.isNotEmpty()) {
            runCatching { Regex(namePattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
        } else null
        val normalizedAddr = address.trim().uppercase(Locale.US)

        val matched = AtomicBoolean(false)
        val latch = java.util.concurrent.CountDownLatch(1)
        val callback = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
                if (matched.get()) return
                val devAddr = runCatching { result.device?.address?.uppercase(Locale.US).orEmpty() }.getOrDefault("")
                val recordName = runCatching { result.scanRecord?.deviceName.orEmpty() }.getOrDefault("")
                val devName = recordName.ifEmpty {
                    runCatching { result.device?.name.orEmpty() }.getOrDefault("")
                }
                if (deviceMatches(devName, devAddr, namePattern, normalizedAddr, matchMode, compiledRegex)) {
                    if (matched.compareAndSet(false, true)) {
                        latch.countDown()
                    }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                latch.countDown()
            }
        }

        return try {
            val settings = android.bluetooth.le.ScanSettings.Builder()
                .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, callback)
            latch.await(timeoutSeconds.coerceIn(2, 15).toLong(), java.util.concurrent.TimeUnit.SECONDS)
            matched.get()
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    internal fun deviceMatches(
        deviceName: String,
        deviceAddress: String,
        namePattern: String,
        normalizedAddress: String,
        matchMode: String,
        compiledRegex: Regex? = null,
    ): Boolean {
        if (normalizedAddress.isNotEmpty() && !deviceAddress.equals(normalizedAddress, ignoreCase = true)) {
            return false
        }
        if (namePattern.isNotEmpty()) {
            val nameOk = when (matchMode) {
                "exact" -> deviceName.equals(namePattern, ignoreCase = true)
                "regex" -> (compiledRegex ?: runCatching { Regex(namePattern, RegexOption.IGNORE_CASE) }.getOrNull())
                    ?.containsMatchIn(deviceName) == true
                else -> deviceName.contains(namePattern, ignoreCase = true)
            }
            if (!nameOk) return false
        }
        return true
    }
}
