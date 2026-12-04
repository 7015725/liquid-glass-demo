package com.flowglass.demo.system

import android.content.Context
import android.os.SystemClock

/**
 * Persisted wall-clock generation.
 *
 * A backward wall-clock jump makes old and new occurrence times incomparable: an event recorded
 * before the jump can look "later" than one recorded after it. The generation is bumped once per
 * observed jump and stamped into every queued system event; the dispatcher then refuses to mix
 * generations in debounce/ALL windows.
 *
 * Detection compares wall time with monotonic uptime, so a rollback that is corrected before any
 * event arrives is still caught: wall barely moves while uptime advances normally. Both values are
 * persisted, so a process restart does not forget the jump. A reboot (uptime went backwards) only
 * resets the baseline, it is not a clock jump.
 */
internal object ClockEpoch {
    private const val PREFS = "clock_epoch"
    private const val KEY_EPOCH = "epoch"
    private const val KEY_LAST_WALL = "last_wall"
    private const val KEY_LAST_ELAPSED = "last_elapsed"

    /** Ignore sub-second NTP jitter; a real rollback/restore is much larger. */
    private const val JUMP_TOLERANCE_MS = 2_000L

    @Synchronized
    fun observe(
        context: Context,
        wallNow: Long = System.currentTimeMillis(),
        elapsedNow: Long = SystemClock.elapsedRealtime(),
    ): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var epoch = prefs.getLong(KEY_EPOCH, 0L)
        val lastWall = prefs.getLong(KEY_LAST_WALL, 0L)
        val lastElapsed = prefs.getLong(KEY_LAST_ELAPSED, 0L)

        val reboot = lastElapsed > 0L && elapsedNow < lastElapsed
        val wallDelta = wallNow - lastWall
        val elapsedDelta = elapsedNow - lastElapsed
        val jumped = !reboot && lastElapsed > 0L && (
            wallDelta + JUMP_TOLERANCE_MS < 0L ||
                kotlin.math.abs(wallDelta - elapsedDelta) > JUMP_TOLERANCE_MS
            )

        if (jumped) epoch += 1
        val editor = prefs.edit()
            .putLong(KEY_EPOCH, epoch)
            .putLong(KEY_LAST_WALL, wallNow)
            .putLong(KEY_LAST_ELAPSED, elapsedNow)
        if (jumped) editor.commit() else editor.apply()
        return epoch
    }

    fun current(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_EPOCH, 0L)

    /** Test/repair hook. */
    internal fun reset(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
