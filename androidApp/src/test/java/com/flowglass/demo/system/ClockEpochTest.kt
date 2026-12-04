package com.flowglass.demo.system

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** FG-EV-04：墙钟与单调时钟不一致时只推进一次世代。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClockEpochTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        ClockEpoch.reset(context)
    }

    @Test
    fun aRollbackAdvancesTheGenerationOnce() {
        val base = 10_000_000L
        assertEquals(0L, ClockEpoch.observe(context, base, 1_000L))
        assertEquals(0L, ClockEpoch.observe(context, base + 1_000, 2_000L))
        assertEquals(1L, ClockEpoch.observe(context, base - 100_000, 3_000L))
        // 墙钟再校正回高位也是一次新的不连续，进入下一代。
        assertEquals(2L, ClockEpoch.observe(context, base + 2_000, 4_000L))
        assertEquals(2L, ClockEpoch.current(context))
    }

    @Test
    fun aRollbackCorrectedBeforeTheNextEventIsStillDetected() {
        val base = 10_000_000L
        assertEquals(0L, ClockEpoch.observe(context, base, 1_000L))
        // 回拨后立刻校正：墙钟只差 500ms，但真实经过了 600 秒。
        assertEquals(1L, ClockEpoch.observe(context, base - 500, 601_000L))
    }

    @Test
    fun aRebootResetsTheBaselineWithoutBumping() {
        val base = 10_000_000L
        assertEquals(0L, ClockEpoch.observe(context, base, 100_000L))
        // uptime 变小说明设备重启，不是墙钟回拨。
        assertEquals(0L, ClockEpoch.observe(context, base + 5_000, 2_000L))
    }

    @Test
    fun aSecondRollbackAdvancesAgain() {
        val base = 10_000_000L
        ClockEpoch.observe(context, base, 1_000L)
        assertEquals(1L, ClockEpoch.observe(context, base - 100_000, 2_000L))
        assertEquals(2L, ClockEpoch.observe(context, base - 200_000, 3_000L))
    }
}
