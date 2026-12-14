package com.flowglass.demo.system.exec

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ScreenOnTimeTest {
    private val min = 60_000L
    private val dayStart = 1_700_006_400_000L // 2023-11-15 00:00:00 UTC

    @Test
    fun calculatorSumsScreenInteractiveIntervalsAcrossMidnightAndShutdown() {
        val events = listOf(
            // Turned on 30 min before midnight -> active at 00:00
            ScreenPowerEvent(ScreenPowerEventType.INTERACTIVE, dayStart - 30 * min),
            // Turned off at 00:20 -> +20m
            ScreenPowerEvent(ScreenPowerEventType.NON_INTERACTIVE, dayStart + 20 * min),
            // On at 08:00, shutdown at 09:00 -> +60m (shutdown must close the interval!)
            ScreenPowerEvent(ScreenPowerEventType.INTERACTIVE, dayStart + 480 * min),
            ScreenPowerEvent(ScreenPowerEventType.SHUTDOWN, dayStart + 540 * min),
            // On at 10:00, still on at 10:15 -> +15m
            ScreenPowerEvent(ScreenPowerEventType.INTERACTIVE, dayStart + 600 * min),
        )
        val now = dayStart + 615 * min
        val durationMs = ScreenOnTimeCalculator.computeTodayDurationMs(
            events = events,
            startOfTodayMs = dayStart,
            nowEpochMs = now,
            currentlyInteractive = true,
        )
        assertEquals(95 * min, durationMs)
    }

    @Test
    fun calculatorReturnsNullWhenUsageEventsAreEmpty() {
        assertNull(
            ScreenOnTimeCalculator.computeTodayDurationMs(
                events = emptyList(),
                startOfTodayMs = dayStart,
                nowEpochMs = dayStart + 120 * min,
                currentlyInteractive = true,
            ),
        )
    }

    @Test
    fun trackerPreservesPostMidnightMinutesWhenScreenStaysOnAcrossMidnight() {
        val context = RuntimeEnvironment.getApplication()
        ScreenOnTimeTracker.resetForTest(context, TimeZone.getTimeZone("UTC"))
        ScreenOnTimeTracker.onScreenOn(context, dayStart - 10 * min)
        // Screen turns off 15 minutes into the new day: today must count 15 minutes, not 0!
        ScreenOnTimeTracker.onScreenOff(context, dayStart + 15 * min)
        assertEquals(15L, ScreenOnTimeTracker.trackedMinutesForTest(context, dayStart + 20 * min))
    }

    @Test
    fun trackerRecoversPersistedActiveSessionAfterProcessRestart() {
        val context = RuntimeEnvironment.getApplication()
        val utc = TimeZone.getTimeZone("UTC")
        ScreenOnTimeTracker.resetForTest(context, utc)
        ScreenOnTimeTracker.onScreenOn(context, dayStart + 60 * min)
        // Simulate process restart in memory (keeping SharedPreferences intact)
        ScreenOnTimeTracker.resetMemoryOnlyForTest(utc)
        assertEquals(
            30L,
            ScreenOnTimeTracker.trackedMinutesForTest(
                context = context,
                nowEpochMs = dayStart + 90 * min,
                isInteractive = true,
                bootEpochMs = dayStart,
            ),
        )
    }
}
