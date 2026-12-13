package com.flowglass.demo.system.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessControlTest {
    @Test
    fun parsesPercentageStringPlainNumberAndJsonObject() {
        assertEquals(50.0, BrightnessControl.parsePercent("50%"), 0.001)
        assertEquals(75.0, BrightnessControl.parsePercent("75"), 0.001)
        assertEquals(30.0, BrightnessControl.parsePercent("""{"value":"30%"}"""), 0.001)
        assertEquals(80.0, BrightnessControl.parsePercent("""{"value":80}"""), 0.001)
        assertEquals(0.0, BrightnessControl.parsePercent("0%"), 0.001)
        assertEquals(100.0, BrightnessControl.parsePercent("100%"), 0.001)
    }

    @Test
    fun scalesPercentToRealHardwareBrightnessRange() {
        assertEquals(128, BrightnessControl.toHardwareValue(50.0, BrightnessRange(1, 255)))
        assertEquals(255, BrightnessControl.toHardwareValue(100.0, BrightnessRange(1, 255)))
        assertEquals(1, BrightnessControl.toHardwareValue(0.0, BrightnessRange(1, 255)))

        // OnePlus / Oplus 12-bit panel (1..4095)
        assertEquals(2048, BrightnessControl.toHardwareValue(50.0, BrightnessRange(1, 4095)))
        assertEquals(4095, BrightnessControl.toHardwareValue(100.0, BrightnessRange(1, 4095)))
        assertEquals(410, BrightnessControl.toHardwareValue(10.0, BrightnessRange(1, 4095)))
    }

    @Test
    fun infersHigherBitDepthTierWhenCurrentValueExceedsDeclaredMax() {
        assertEquals(2047, BrightnessControl.inferMaxFromCurrent(declaredMax = 255, currentValue = 1800))
        assertEquals(4095, BrightnessControl.inferMaxFromCurrent(declaredMax = 255, currentValue = 2800))
        assertEquals(8191, BrightnessControl.inferMaxFromCurrent(declaredMax = 255, currentValue = 5000))
        assertEquals(255, BrightnessControl.inferMaxFromCurrent(declaredMax = 255, currentValue = 128))
    }

    @Test
    fun rootCommandWritesManualModeScaledIntFloatAndDisplayServiceBrightness() {
        val cmd = BrightnessControl.buildRootCommand(
            percent = 50.0,
            range = BrightnessRange(1, 4095),
            sdkInt = 34,
        )
        assertTrue(cmd.contains("settings put system screen_brightness_mode 0"))
        assertTrue(cmd.contains("settings put system screen_brightness 2048"))
        assertTrue(cmd.contains("settings put system screen_brightness_float 0.5000"))
        assertTrue(cmd.contains("cmd display set-brightness 0.5000"))
        // cmd display must run AFTER settings put so it is never overwritten by a stale integer scale.
        assertTrue(
            cmd.indexOf("settings put system screen_brightness 2048") <
                cmd.indexOf("cmd display set-brightness 0.5000"),
        )
    }
}
