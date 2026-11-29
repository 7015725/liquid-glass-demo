package com.flowglass.demo.system.trigger

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootDedupeTest {

    @After
    fun reset() = TriggerService.resetBootWindowForTest()

    @Test
    fun theFirstBootEventWins() {
        assertTrue(TriggerService.claimBootWindow(1_000_000L))
    }

    @Test
    fun aSecondEventInsideTheWindowIsDropped() {
        assertTrue(TriggerService.claimBootWindow(1_000_000L))
        assertFalse(TriggerService.claimBootWindow(1_000_000L + 59_000L))
    }

    @Test
    fun theWindowReopensAfterAMinute() {
        assertTrue(TriggerService.claimBootWindow(1_000_000L))
        assertTrue(TriggerService.claimBootWindow(1_000_000L + 60_000L))
    }

    @Test
    fun aClockThatWentBackwardsDoesNotBlockForever() {
        assertTrue(TriggerService.claimBootWindow(2_000_000L))
        assertTrue(TriggerService.claimBootWindow(1_000_000L))
    }
}
