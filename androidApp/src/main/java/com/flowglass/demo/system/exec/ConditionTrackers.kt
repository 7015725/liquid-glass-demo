package com.flowglass.demo.system.exec

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Root
import com.flowglass.engine.ColorPointSpec
import com.flowglass.engine.ExecutionLayer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

/**
 * Accumulates today's screen-on duration while the app process / TriggerService is alive.
 * Persists daily totals in SharedPreferences so restarts within the same day keep the sum.
 */
internal object ScreenOnTimeTracker {
    private const val PREFS = "flowglass_condition_state"
    private const val KEY_DAY = "screen_on_day"
    private const val KEY_ACCUMULATED_MS = "screen_on_accumulated_ms"

    private val lock = Any()
    private val started = AtomicBoolean(false)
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
        synchronized(lock) {
            loadOrRolloverLocked(app, nowEpochMs)
            val interactive = runCatching {
                app.getSystemService(PowerManager::class.java)?.isInteractive == true
            }.getOrDefault(false)
            if (interactive && sessionStartMs == null) {
                sessionStartMs = nowEpochMs
            }
        }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            app.registerReceiver(receiver, filter)
        }.onFailure {
            started.set(false)
        }
    }

    fun onScreenOn(context: Context, nowEpochMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            loadOrRolloverLocked(context.applicationContext, nowEpochMs)
            if (sessionStartMs == null) sessionStartMs = nowEpochMs
        }
    }

    fun onScreenOff(context: Context, nowEpochMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val app = context.applicationContext
            loadOrRolloverLocked(app, nowEpochMs)
            val start = sessionStartMs
            if (start != null && nowEpochMs > start) {
                accumulatedMs += (nowEpochMs - start)
                saveLocked(app)
            }
            sessionStartMs = null
        }
    }

    fun todayDurationMinutes(context: Context, nowEpochMs: Long = System.currentTimeMillis()): Long {
        ensureStarted(context, nowEpochMs)
        synchronized(lock) {
            val app = context.applicationContext
            loadOrRolloverLocked(app, nowEpochMs)
            val live = sessionStartMs?.let { start ->
                if (nowEpochMs > start) nowEpochMs - start else 0L
            } ?: 0L
            return ((accumulatedMs + live) / 60_000L).coerceAtLeast(0L)
        }
    }

    private fun loadOrRolloverLocked(context: Context, nowEpochMs: Long) {
        val day = dayKey(nowEpochMs)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (currentDay.isEmpty()) {
            val savedDay = prefs.getString(KEY_DAY, "").orEmpty()
            if (savedDay == day) {
                currentDay = day
                accumulatedMs = prefs.getLong(KEY_ACCUMULATED_MS, 0L).coerceAtLeast(0L)
            } else {
                currentDay = day
                accumulatedMs = 0L
                saveLocked(context)
            }
            return
        }
        if (currentDay != day) {
            currentDay = day
            accumulatedMs = 0L
            if (sessionStartMs != null) sessionStartMs = nowEpochMs
            saveLocked(context)
        }
    }

    private fun saveLocked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DAY, currentDay)
            .putLong(KEY_ACCUMULATED_MS, accumulatedMs)
            .apply()
    }

    private fun dayKey(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochMs))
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
