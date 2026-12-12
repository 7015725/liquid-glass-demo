package com.flowglass.demo.system.trigger

import android.util.Log
import com.flowglass.demo.system.Root
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Streams `logcat -v brief` through su and emits parsed lines. This is Root-only: since Android
 * 4.1 a normal app cannot read other processes' logs. The source is installed only while an
 * enabled rule listens to `trigger.logcat`; stopping it destroys the child process.
 */
internal class LogcatSource(
    private val scope: CoroutineScope,
    private val emit: TriggerEmit,
) {
    private val process = AtomicReference<Process?>(null)
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val su = Root.findSu()
        if (su == null) {
            Log.w(TAG, "logcat trigger requested without a usable su binary")
            return
        }
        job = scope.launch(Dispatchers.IO) {
            val child = try {
                ProcessBuilder(su, "-c", "exec logcat -v brief")
                    .redirectErrorStream(true)
                    .start()
            } catch (failure: Throwable) {
                Log.w(TAG, "cannot start logcat through su", failure)
                return@launch
            }
            process.set(child)
            var windowStart = System.nanoTime()
            var windowCount = 0
            try {
                child.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (!isActive) break
                        val now = System.nanoTime()
                        if (now - windowStart >= 1_000_000_000L) {
                            windowStart = now
                            windowCount = 0
                        }
                        if (windowCount >= MAX_LINES_PER_SECOND) continue
                        windowCount++
                        val parsed = parse(line) ?: continue
                        emit(
                            TriggerKinds.LOGCAT,
                            TriggerSource.LOGCAT,
                            mapOf(
                                "log.line" to parsed.message.take(MAX_LINE_CHARS),
                                "log.tag" to parsed.tag.take(MAX_TAG_CHARS),
                                "log.level" to parsed.level,
                                "log.pid" to parsed.pid.toString(),
                            ),
                        )
                    }
                }
            } catch (failure: Throwable) {
                if (isActive) Log.w(TAG, "logcat stream ended", failure)
            } finally {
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

    internal data class Line(val level: String, val tag: String, val pid: Int, val message: String)

    /** Parses `D/Tag( 1234): message`; unknown lines are ignored. */
    internal fun parse(raw: String): Line? {
        if (raw.isEmpty() || raw.length > MAX_RAW_CHARS) return null
        val match = BRIEF.matchEntire(raw) ?: return null
        val level = match.groupValues[1].uppercase()
        val tag = match.groupValues[2].trim()
        val pid = match.groupValues[3].toIntOrNull() ?: return null
        val message = match.groupValues[4]
        if (tag.isEmpty()) return null
        return Line(level, tag, pid, message)
    }

    private companion object {
        const val TAG = "FlowGlass/LogcatTrigger"
        const val MAX_LINES_PER_SECOND = 100
        const val MAX_LINE_CHARS = 4_096
        const val MAX_TAG_CHARS = 64
        const val MAX_RAW_CHARS = 8_192
        val BRIEF = Regex("""^([VDIWEFA])/(.+?)\s*\(\s*(\d+)\):\s?(.*)$""")
    }
}
