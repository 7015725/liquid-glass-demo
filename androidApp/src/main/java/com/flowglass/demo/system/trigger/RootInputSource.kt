package com.flowglass.demo.system.trigger

import android.content.Context
import android.util.Log
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Global touch/back observation through `getevent`. Kernel input events are visible only to root,
 * but they are the only way to see gestures that SystemUI consumes before an app can observe them.
 *
 * Only the enabled gesture rules install this source. A gesture is emitted after the touch ends;
 * touch move traffic never reaches the dispatcher.
 */
internal data class InputRange(val maxX: Float, val maxY: Float)

private val RANGE_DEVICE = Regex("""^add device \d+: (\S+)$""")
private val RANGE_ABS = Regex("""^(ABS_MT_POSITION_[XY]|ABS_[XY])\s*:\s*value .*?max (\d+)""")

/** Parses `getevent -lp` output into coordinate ranges for touch devices. */
internal fun parseInputRanges(lines: Sequence<String>): Map<String, InputRange> {
    val ranges = mutableMapOf<String, InputRange>()
    var device: String? = null
    var maxX = 0f
    var maxY = 0f

    fun commit() {
        val path = device ?: return
        if (maxX > 0f && maxY > 0f) {
            ranges[path] = InputRange(maxX, maxY)
        }
    }

    for (raw in lines) {
        val line = raw.trim()
        val path = RANGE_DEVICE.matchEntire(line)?.groupValues?.get(1)
        if (path != null) {
            commit()
            device = path
            maxX = 0f
            maxY = 0f
            continue
        }
        val abs = RANGE_ABS.find(line) ?: continue
        when (abs.groupValues[1]) {
            "ABS_MT_POSITION_X", "ABS_X" ->
                maxX = maxOf(maxX, abs.groupValues[2].toFloatOrNull() ?: 0f)
            "ABS_MT_POSITION_Y", "ABS_Y" ->
                maxY = maxOf(maxY, abs.groupValues[2].toFloatOrNull() ?: 0f)
        }
    }
    commit()
    return ranges
}

internal class RootInputSource(
    private val context: Context,
    private val scope: CoroutineScope,
    private val emit: TriggerEmit,
) {
    private class Touch {
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        var startedAt = 0L
        var down = false
        var ended = false
        var hasStart = false
        var slot = -1
    }

    private val process = AtomicReference<Process?>(null)
    private var job: Job? = null
    private var lastBackAt = 0L

    fun start() {
        if (job?.isActive == true) return
        val su = Root.findSu()
        if (su == null) {
            Log.w(TAG, "gesture trigger requested without a usable su binary")
            return
        }
        job = scope.launch(Dispatchers.IO) {
            val ranges = readRanges(su)
            if (ranges.isEmpty()) {
                Log.w(TAG, "no touchscreen with ABS ranges was found; gestures stay disabled")
                return@launch
            }
            val child = try {
                ProcessBuilder(su, "-c", "exec getevent -lt").redirectErrorStream(true).start()
            } catch (failure: Throwable) {
                Log.w(TAG, "cannot start getevent through su", failure)
                return@launch
            }
            process.set(child)
            Log.i(TAG, "getevent -lt started")
            val touches = mutableMapOf<String, Touch>()
            try {
                child.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!isActive) break
                        handleLine(line, ranges, touches)
                    }
                }
            } catch (failure: Throwable) {
                if (isActive) Log.w(TAG, "getevent stream ended", failure)
            } finally {
                Log.i(TAG, "getevent -lt stopped")
                process.compareAndSet(child, null)
                runCatching { child.destroy() }
                runCatching { child.destroyForcibly() }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        process.getAndSet(null)?.let {
            runCatching { it.destroy() }
            runCatching { it.destroyForcibly() }
        }
    }

    fun isRunning(): Boolean = job?.isActive == true

    /** Reads `getevent -lp` once and returns coordinate ranges for each direct touch device. */
    private fun readRanges(su: String): Map<String, InputRange> {
        val ranges = mutableMapOf<String, InputRange>()
        val child = try {
            ProcessBuilder(su, "-c", "exec getevent -lp").redirectErrorStream(true).start()
        } catch (failure: Throwable) {
            Log.w(TAG, "cannot list input devices", failure)
            return ranges
        }
        val watchdog = Thread({
            try {
                if (!child.waitFor(3, TimeUnit.SECONDS)) {
                    Log.w(TAG, "getevent -lp timed out; destroying")
                    child.destroy()
                    child.destroyForcibly()
                }
            } catch (_: InterruptedException) {
            }
        }, "flowglass-getevent-lp-timeout").apply {
            isDaemon = true
            start()
        }
        try {
            var count = 0
            val lines = child.inputStream.bufferedReader().lineSequence().onEach { count++ }
            ranges.putAll(parseInputRanges(lines))
            Log.i(TAG, "getevent -lp lines=$count ranges=${ranges.size}")
            child.waitFor(2, TimeUnit.SECONDS)
        } catch (failure: Throwable) {
            Log.w(TAG, "cannot parse input device ranges", failure)
        } finally {
            watchdog.interrupt()
            runCatching { child.destroy() }
            runCatching { child.destroyForcibly() }
        }
        return ranges
    }

    private fun handleLine(
        line: String,
        ranges: Map<String, InputRange>,
        touches: MutableMap<String, Touch>,
    ) {
        val match = EVENT.matchEntire(line) ?: return
        val device = match.groupValues[1]
        val type = match.groupValues[2]
        val code = match.groupValues[3]
        val value = match.groupValues[4].trim()
        val touch = touches.getOrPut(device) { Touch() }
        when {
            type == "EV_ABS" && code == "ABS_MT_SLOT" -> {
                touch.slot = value.toLongOrNull(16)?.toInt() ?: -1
            }
            type == "EV_ABS" && (code == "ABS_MT_POSITION_X" || code == "ABS_X") -> {
                if (code == "ABS_MT_POSITION_X" && touch.slot > 0) return
                val range = ranges[device] ?: return
                val raw = value.toLongOrNull(16)?.toFloat() ?: return
                touch.x = (raw / range.maxX).coerceIn(0f, 1f)
                markStart(touch)
            }
            type == "EV_ABS" && (code == "ABS_MT_POSITION_Y" || code == "ABS_Y") -> {
                if (code == "ABS_MT_POSITION_Y" && touch.slot > 0) return
                val range = ranges[device] ?: return
                val raw = value.toLongOrNull(16)?.toFloat() ?: return
                touch.y = (raw / range.maxY).coerceIn(0f, 1f)
                markStart(touch)
            }
            type == "EV_ABS" && code == "ABS_MT_TRACKING_ID" -> {
                if (touch.slot > 0) return
                if (value.equals("ffffffff", ignoreCase = true)) {
                    touch.ended = true
                } else {
                    begin(touch)
                }
            }
            type == "EV_KEY" && code == "BTN_TOUCH" && touch.slot <= 0 -> {
                if (value == "DOWN" || value == "1") begin(touch) else touch.ended = true
            }
            type == "EV_KEY" && code == "KEY_BACK" && (value == "DOWN" || value == "1") -> {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastBackAt >= BACK_DEDUPE_MS) {
                    lastBackAt = now
                    emit(
                        TriggerKinds.BACK_NAV,
                        TriggerSource.ROOT_INPUT,
                        mapOf("back.mode" to "button", "back.side" to ""),
                    )
                }
            }
            type == "EV_SYN" && code == "SYN_REPORT" && touch.ended -> {
                finish(touch)
                touch.ended = false
            }
        }
    }

    private fun begin(touch: Touch) {
        if (touch.down) return
        touch.down = true
        touch.ended = false
        touch.hasStart = false
        touch.startedAt = android.os.SystemClock.uptimeMillis()
    }

    private fun markStart(touch: Touch) {
        if (!touch.down || touch.hasStart) return
        touch.startX = touch.x
        touch.startY = touch.y
        touch.hasStart = true
    }

    private fun finish(touch: Touch) {
        touch.down = false
        touch.slot = 0
        if (touch.startedAt <= 0L || !touch.hasStart) return
        val duration = (android.os.SystemClock.uptimeMillis() - touch.startedAt).toInt()
        touch.startedAt = 0L
        val geometry = GestureClassifier.classify(
            startX = touch.startX,
            startY = touch.startY,
            endX = touch.x,
            endY = touch.y,
            rotation = rotation(),
            durationMs = duration,
            edgeThickness = SystemHookSettings.gestureThickness(context),
            activeLength = SystemHookSettings.gestureActiveLength(context),
        ) ?: return
        val data = mapOf(
            "gesture.direction" to geometry.direction,
            "gesture.edge" to geometry.edge,
            "gesture.corner" to geometry.corner,
            "gesture.segment" to geometry.segment,
            "gesture.distance" to geometry.distance.toString(),
            "gesture.duration" to geometry.duration.toString(),
        )
        emit(TriggerKinds.SCREEN_GESTURE, TriggerSource.ROOT_INPUT, data)
        // Corner first: TriggerHost lets an executed corner rule claim the sibling edge event.
        if (geometry.corner.isNotEmpty()) {
            emit(TriggerKinds.CORNER_SWIPE, TriggerSource.ROOT_INPUT, data)
        }
        if (geometry.edge.isNotEmpty()) {
            emit(TriggerKinds.EDGE_GESTURE, TriggerSource.ROOT_INPUT, data)
        }
        val back = (geometry.edge == "left" && geometry.direction == "right") ||
            (geometry.edge == "right" && geometry.direction == "left")
        if (back && geometry.distance >= BACK_MIN_DISTANCE_PERCENT) {
            emit(
                TriggerKinds.BACK_NAV,
                TriggerSource.ROOT_INPUT,
                mapOf("back.mode" to "gesture", "back.side" to geometry.edge),
            )
        }
    }

    /**
     * Raw touch coordinates use the panel's natural orientation. Convert them to the current
     * display orientation before edge/corner classification.
     */
    @Suppress("DEPRECATION")
    private fun rotation(): Int =
        runCatching {
            // Context#getDisplay is API 30+; minSdk is 26, so guard instead of letting the call
            // throw NoSuchMethodError on older devices.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.display?.rotation
            } else {
                null
            }
        }.getOrNull()
            ?: runCatching {
                context.getSystemService(android.view.WindowManager::class.java)?.defaultDisplay?.rotation
            }.getOrNull()
            ?: 0

    private companion object {
        const val TAG = "FlowGlass/RootInput"
        const val BACK_MIN_DISTANCE_PERCENT = 4
        const val BACK_DEDUPE_MS = 400L

        val EVENT = Regex("""^\[\s*[\d.]+\]\s+(\S+):\s+(\S+)\s+(\S+)\s*(.*)$""")
    }
}

internal data class GestureGeometry(
    val direction: String,
    val edge: String,
    val corner: String,
    val segment: String,
    val distance: Int,
    val duration: Int,
)

/** Pure gesture classification shared with unit tests; no Android or root dependency. */
internal object GestureClassifier {
    private const val EDGE_ZONE = 0.06f
    private const val CORNER_ZONE = 0.12f
    private const val MIN_DISTANCE_PERCENT = 3
    private const val MAX_DURATION_MS = 5_000

    fun classify(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        rotation: Int,
        durationMs: Int,
        edgeThickness: Float = EDGE_ZONE,
        activeLength: Float = 1f,
    ): GestureGeometry? {
        if (durationMs > MAX_DURATION_MS) return null
        val (sx, sy) = rotate(startX, startY, rotation)
        val (ex, ey) = rotate(endX, endY, rotation)
        val dx = ex - sx
        val dy = ey - sy
        val distance = (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) * 100f).toInt()
        if (distance < MIN_DISTANCE_PERCENT) return null
        val direction = if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) {
            if (dx >= 0) "right" else "left"
        } else {
            if (dy >= 0) "down" else "up"
        }
        val edge = edgeThickness.coerceIn(0.01f, 0.25f)
        val length = activeLength.coerceIn(0.1f, 1f)
        val spanStart = (1f - length) / 2f
        val spanEnd = (1f + length) / 2f
        fun inSpan(value: Float) = value in spanStart..spanEnd
        val edgeName = when {
            sx <= edge && inSpan(sy) -> "left"
            sx >= 1f - edge && inSpan(sy) -> "right"
            sy <= edge && inSpan(sx) -> "top"
            sy >= 1f - edge && inSpan(sx) -> "bottom"
            else -> ""
        }
        val corner = when {
            sx <= CORNER_ZONE && sy <= CORNER_ZONE -> "top_left"
            sx >= 1f - CORNER_ZONE && sy <= CORNER_ZONE -> "top_right"
            sx <= CORNER_ZONE && sy >= 1f - CORNER_ZONE -> "bottom_left"
            sx >= 1f - CORNER_ZONE && sy >= 1f - CORNER_ZONE -> "bottom_right"
            else -> ""
        }
        val segment = when (edgeName) {
            "left", "right" -> segmentOf(sy, spanStart, length)
            "top", "bottom" -> segmentOf(sx, spanStart, length)
            else -> ""
        }
        return GestureGeometry(direction, edgeName, corner, segment, distance, durationMs)
    }

    /** start/middle/end within the centered active span; left/right use y, top/bottom use x. */
    private fun segmentOf(value: Float, start: Float, length: Float): String {
        val t = ((value - start) / length).coerceIn(0f, 1f)
        return when {
            t < 1f / 3f -> "start"
            t < 2f / 3f -> "middle"
            else -> "end"
        }
    }

    private fun rotate(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        1 -> y to (1f - x)
        2 -> (1f - x) to (1f - y)
        3 -> (1f - y) to x
        else -> x to y
    }
}
