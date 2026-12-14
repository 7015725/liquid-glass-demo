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
internal data class InputRange(
    val maxX: Float,
    val maxY: Float,
    val minX: Float = 0f,
    val minY: Float = 0f,
) {
    val spanX: Float get() = (maxX - minX).coerceAtLeast(1f)
    val spanY: Float get() = (maxY - minY).coerceAtLeast(1f)
    val aspectRatio: Float get() = (spanY / spanX).coerceIn(0.25f, 4f)

    fun normalizeX(raw: Float): Float = ((raw - minX) / spanX).coerceIn(0f, 1f)
    fun normalizeY(raw: Float): Float = ((raw - minY) / spanY).coerceIn(0f, 1f)
}

internal data class CompletedTouch(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val durationMs: Int,
    val aspectRatio: Float,
)

private val RANGE_DEVICE = Regex("""^add device \d+: (\S+)$""")
private val RANGE_ABS = Regex("""\b(ABS_MT_POSITION_[XY]|ABS_[XY])\s*:\s*value\s+-?\d+,\s*min\s+(-?\d+),\s*max\s+(\d+)""")

/** Parses `getevent -lp` output into coordinate ranges for touch devices. */
internal fun parseInputRanges(lines: Sequence<String>): Map<String, InputRange> {
    val ranges = mutableMapOf<String, InputRange>()
    var device: String? = null
    var mtMinX = 0f
    var mtMaxX = 0f
    var mtMinY = 0f
    var mtMaxY = 0f
    var hasMtX = false
    var hasMtY = false
    var stMinX = 0f
    var stMaxX = 0f
    var stMinY = 0f
    var stMaxY = 0f
    var hasStX = false
    var hasStY = false

    fun commit() {
        val path = device ?: return
        if (hasMtX && hasMtY && mtMaxX > mtMinX && mtMaxY > mtMinY) {
            ranges[path] = InputRange(maxX = mtMaxX, maxY = mtMaxY, minX = mtMinX, minY = mtMinY)
        } else if (hasStX && hasStY && stMaxX > stMinX && stMaxY > stMinY) {
            ranges[path] = InputRange(maxX = stMaxX, maxY = stMaxY, minX = stMinX, minY = stMinY)
        }
    }

    for (raw in lines) {
        val line = raw.trim()
        val path = RANGE_DEVICE.matchEntire(line)?.groupValues?.get(1)
        if (path != null) {
            commit()
            device = path
            mtMinX = 0f; mtMaxX = 0f; mtMinY = 0f; mtMaxY = 0f; hasMtX = false; hasMtY = false
            stMinX = 0f; stMaxX = 0f; stMinY = 0f; stMaxY = 0f; hasStX = false; hasStY = false
            continue
        }
        val abs = RANGE_ABS.find(line) ?: continue
        val minVal = abs.groupValues[2].toFloatOrNull() ?: 0f
        val maxVal = abs.groupValues[3].toFloatOrNull() ?: 0f
        when (abs.groupValues[1]) {
            "ABS_MT_POSITION_X" -> {
                if (!hasMtX || maxVal > mtMaxX) {
                    mtMinX = minVal
                    mtMaxX = maxVal
                    hasMtX = true
                }
            }
            "ABS_MT_POSITION_Y" -> {
                if (!hasMtY || maxVal > mtMaxY) {
                    mtMinY = minVal
                    mtMaxY = maxVal
                    hasMtY = true
                }
            }
            "ABS_X" -> {
                if (!hasStX || maxVal > stMaxX) {
                    stMinX = minVal
                    stMaxX = maxVal
                    hasStX = true
                }
            }
            "ABS_Y" -> {
                if (!hasStY || maxVal > stMaxY) {
                    stMinY = minVal
                    stMaxY = maxVal
                    hasStY = true
                }
            }
        }
    }
    commit()
    return ranges
}

/**
 * Pure Linux MT Protocol B (and single-touch fallback) parser for `getevent -lt`.
 *
 * Key invariants:
 * - Never snapshot `(startX, startY)` on the first single-axis event; wait for `SYN_REPORT`
 *   so both X and Y belong to the same first frame (avoiding stale Y/X from the previous touch).
 * - Never overwrite `currentSlot` on finger lift: MT Protocol B keeps the kernel's slot cursor.
 * - Track whichever slot goes down first as `primarySlot` (not hardcoded slot 0), and suppress
 *   gestures when a second finger touches down (`multiTouch`) until all fingers lift.
 */
internal class RootTouchTracker(
    private val ranges: Map<String, InputRange>,
    private val onBackKey: (uptimeMs: Long) -> Unit = {},
    private val onCompleted: (CompletedTouch) -> Unit,
) {
    private class SlotState {
        var x: Float = Float.NaN
        var y: Float = Float.NaN
        var active: Boolean = false
        var ended: Boolean = false
    }

    private class DeviceState {
        var currentSlot: Int = 0
        val slots = mutableMapOf<Int, SlotState>()
        var primarySlot: Int? = null
        var hasStart: Boolean = false
        var startX: Float = 0f
        var startY: Float = 0f
        var startedAt: Long = 0L
        var multiTouch: Boolean = false
        var usedMtProtocol: Boolean = false

        fun slot(id: Int): SlotState = slots.getOrPut(id) { SlotState() }
        fun activeCount(): Int = slots.values.count { it.active }
    }

    private val devices = mutableMapOf<String, DeviceState>()

    fun accept(line: String, uptimeMs: Long) {
        val match = EVENT_REGEX.matchEntire(line) ?: return
        val device = match.groupValues[1]
        val type = match.groupValues[2]
        val code = match.groupValues[3]
        val value = match.groupValues[4].trim()
        val state = devices.getOrPut(device) { DeviceState() }

        when {
            type == "EV_ABS" && code == "ABS_MT_SLOT" -> {
                state.usedMtProtocol = true
                state.currentSlot = value.toLongOrNull(16)?.toInt() ?: 0
            }
            type == "EV_ABS" && code == "ABS_MT_TRACKING_ID" -> {
                state.usedMtProtocol = true
                val slot = state.slot(state.currentSlot)
                if (value.equals("ffffffff", ignoreCase = true)) {
                    if (slot.active) slot.ended = true
                } else {
                    markSlotDown(state, state.currentSlot, uptimeMs)
                }
            }
            type == "EV_ABS" && code == "ABS_MT_POSITION_X" -> {
                state.usedMtProtocol = true
                val range = ranges[device] ?: return
                val raw = value.toLongOrNull(16)?.toFloat() ?: return
                state.slot(state.currentSlot).x = range.normalizeX(raw)
            }
            type == "EV_ABS" && code == "ABS_MT_POSITION_Y" -> {
                state.usedMtProtocol = true
                val range = ranges[device] ?: return
                val raw = value.toLongOrNull(16)?.toFloat() ?: return
                state.slot(state.currentSlot).y = range.normalizeY(raw)
            }
            type == "EV_ABS" && code == "ABS_X" && !state.usedMtProtocol -> {
                val range = ranges[device] ?: return
                val raw = value.toLongOrNull(16)?.toFloat() ?: return
                state.slot(SINGLE_TOUCH_SLOT).x = range.normalizeX(raw)
            }
            type == "EV_ABS" && code == "ABS_Y" && !state.usedMtProtocol -> {
                val range = ranges[device] ?: return
                val raw = value.toLongOrNull(16)?.toFloat() ?: return
                state.slot(SINGLE_TOUCH_SLOT).y = range.normalizeY(raw)
            }
            type == "EV_KEY" && code == "BTN_TOUCH" && !state.usedMtProtocol -> {
                if (value == "DOWN" || value == "1") {
                    markSlotDown(state, SINGLE_TOUCH_SLOT, uptimeMs)
                } else {
                    val slot = state.slot(SINGLE_TOUCH_SLOT)
                    if (slot.active) slot.ended = true
                }
            }
            type == "EV_KEY" && code == "KEY_BACK" && (value == "DOWN" || value == "1") -> {
                onBackKey(uptimeMs)
            }
            type == "EV_SYN" && code == "SYN_REPORT" -> {
                commitFrame(device, state, uptimeMs)
            }
        }
    }

    private fun markSlotDown(state: DeviceState, slotId: Int, uptimeMs: Long) {
        val slot = state.slot(slotId)
        val wasActive = slot.active
        slot.active = true
        slot.ended = false
        if (!wasActive) {
            val active = state.activeCount()
            if (active == 1 && !state.multiTouch) {
                state.primarySlot = slotId
                state.hasStart = false
                state.startedAt = uptimeMs
            } else if (active > 1) {
                state.multiTouch = true
            }
        }
    }

    private fun commitFrame(device: String, state: DeviceState, uptimeMs: Long) {
        val primaryId = state.primarySlot
        if (primaryId != null && !state.hasStart) {
            val primary = state.slots[primaryId]
            if (primary != null && !primary.x.isNaN() && !primary.y.isNaN()) {
                state.startX = primary.x
                state.startY = primary.y
                state.hasStart = true
            }
        }

        val primarySlot = primaryId?.let { state.slots[it] }
        if (primarySlot != null && primarySlot.ended) {
            val shouldEmit = !state.multiTouch && state.hasStart &&
                !primarySlot.x.isNaN() && !primarySlot.y.isNaN() && state.startedAt > 0L
            val duration = (uptimeMs - state.startedAt).toInt().coerceAtLeast(0)
            val aspectRatio = ranges[device]?.aspectRatio ?: 1f
            val completed = if (shouldEmit) {
                CompletedTouch(
                    startX = state.startX,
                    startY = state.startY,
                    endX = primarySlot.x,
                    endY = primarySlot.y,
                    durationMs = duration,
                    aspectRatio = aspectRatio,
                )
            } else null

            primarySlot.active = false
            primarySlot.ended = false
            state.primarySlot = null
            state.hasStart = false
            state.startedAt = 0L

            if (completed != null) onCompleted(completed)
        }

        for (slot in state.slots.values) {
            if (slot.ended) {
                slot.active = false
                slot.ended = false
            }
        }
        if (state.activeCount() == 0) {
            state.multiTouch = false
            state.primarySlot = null
            state.hasStart = false
            state.startedAt = 0L
        }
    }

    private companion object {
        const val SINGLE_TOUCH_SLOT = -1
        val EVENT_REGEX = Regex("""^\[\s*[\d.]+\]\s+(\S+):\s+(\S+)\s+(\S+)\s*(.*)$""")
    }
}

internal class RootInputSource(
    private val context: Context,
    private val scope: CoroutineScope,
    private val emit: TriggerEmit,
) {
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
            val tracker = RootTouchTracker(
                ranges = ranges,
                onBackKey = { now ->
                    if (now - lastBackAt >= BACK_DEDUPE_MS) {
                        lastBackAt = now
                        emit(
                            TriggerKinds.BACK_NAV,
                            TriggerSource.ROOT_INPUT,
                            mapOf("back.mode" to "button", "back.side" to ""),
                        )
                    }
                },
                onCompleted = { touch -> dispatchTouch(touch) },
            )
            try {
                child.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!isActive) break
                        tracker.accept(line, android.os.SystemClock.uptimeMillis())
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

    private fun dispatchTouch(touch: CompletedTouch) {
        val geometry = GestureClassifier.classify(
            startX = touch.startX,
            startY = touch.startY,
            endX = touch.endX,
            endY = touch.endY,
            rotation = rotation(),
            durationMs = touch.durationMs,
            edgeThickness = SystemHookSettings.gestureThickness(context),
            activeLength = SystemHookSettings.gestureActiveLength(context),
            aspectRatio = displayAspectRatio(fallback = touch.aspectRatio),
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
        if (geometry.corner.isNotEmpty() && geometry.duration <= EDGE_MAX_DURATION_MS) {
            emit(TriggerKinds.CORNER_SWIPE, TriggerSource.ROOT_INPUT, data)
        }
        if (shouldEmitEdgeGesture(geometry.edge, geometry.duration)) {
            emit(TriggerKinds.EDGE_GESTURE, TriggerSource.ROOT_INPUT, data)
        }
        val back = (geometry.edge == "left" && geometry.direction == "right") ||
            (geometry.edge == "right" && geometry.direction == "left")
        if (back && geometry.distance >= BACK_MIN_DISTANCE_PERCENT && geometry.duration <= EDGE_MAX_DURATION_MS) {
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
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.display.rotation
            } else {
                null
            }
        }.getOrNull()
            ?: runCatching {
                context.getSystemService(android.view.WindowManager::class.java)?.defaultDisplay?.rotation
            }.getOrNull()
            ?: 0

    /**
     * Natural portrait aspect ratio (longEdge / shortEdge) of the real display.
     * Touch controllers often report square raw ranges (e.g. 0..32767 on both X and Y) even on
     * 20:9 displays, so the display metrics are authoritative over raw ABS max ratios.
     */
    @Suppress("DEPRECATION")
    private fun displayAspectRatio(fallback: Float): Float {
        val bounds = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val b = context.getSystemService(android.view.WindowManager::class.java)
                    ?.maximumWindowMetrics?.bounds
                if (b != null && b.width() > 0 && b.height() > 0) b.width() to b.height() else null
            } else null
        }.getOrNull() ?: runCatching {
            val dm = context.resources.displayMetrics
            if (dm.widthPixels > 0 && dm.heightPixels > 0) dm.widthPixels to dm.heightPixels else null
        }.getOrNull()
        if (bounds == null) return fallback
        val longEdge = maxOf(bounds.first, bounds.second).toFloat()
        val shortEdge = minOf(bounds.first, bounds.second).toFloat().coerceAtLeast(1f)
        return (longEdge / shortEdge).coerceIn(0.25f, 4f)
    }

    internal companion object {
        const val TAG = "FlowGlass/RootInput"
        const val BACK_MIN_DISTANCE_PERCENT = 4
        const val BACK_DEDUPE_MS = 400L
        const val EDGE_MAX_DURATION_MS = 1_500

        fun shouldEmitEdgeGesture(edge: String, durationMs: Int): Boolean =
            edge.isNotEmpty() && durationMs in 0..EDGE_MAX_DURATION_MS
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
        aspectRatio: Float = 1f,
    ): GestureGeometry? {
        if (durationMs > MAX_DURATION_MS) return null
        val (sx, sy) = rotate(startX, startY, rotation)
        val (ex, ey) = rotate(endX, endY, rotation)
        val dx = ex - sx
        val dy = ey - sy
        val safeAspect = aspectRatio.coerceIn(0.25f, 4f)
        // Scale deltas into uniform physical short-edge units so a 20:9 phone does not distort
        // horizontal thumb jitter by 2.2x during vertical scrolling, and top/bottom swipes require
        // the same physical travel as left/right swipes.
        val portrait = rotation == 0 || rotation == 2
        val physDx = if (portrait) dx else dx * safeAspect
        val physDy = if (portrait) dy * safeAspect else dy
        val distance = (maxOf(kotlin.math.abs(physDx), kotlin.math.abs(physDy)) * 100f).toInt()
        if (distance < MIN_DISTANCE_PERCENT) return null
        val direction = if (kotlin.math.abs(physDx) >= kotlin.math.abs(physDy)) {
            if (physDx >= 0) "right" else "left"
        } else {
            if (physDy >= 0) "down" else "up"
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
