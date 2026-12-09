package com.flowglass.demo.system.trigger

import android.content.Context
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * `trigger.mobile_data` used to lose its fallback: the `Settings.Global.mobile_data` branch sat
 * inside the same `runCatching` as the permission-gated `isDataEnabled`, so a denied
 * `READ_PHONE_STATE` threw past the fallback and the condition became "unknown" on most devices.
 * These assertions fail if the ordering regresses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MobileDataStateTest {
    private fun app(): Context = RuntimeEnvironment.getApplication()

    @Test
    fun securityExceptionFallsBackToTheSettingsSwitch() {
        assertEquals(
            true,
            resolveMobileDataState(
                readTelephony = { throw SecurityException("READ_PHONE_STATE denied") },
                readSettings = { true },
            ),
        )
    }

    @Test
    fun telephonyAnswerWinsOverTheSettingsSwitch() {
        assertEquals(
            false,
            resolveMobileDataState(readTelephony = { false }, readSettings = { true }),
        )
    }

    @Test
    fun bothUnknownStaysNull() {
        assertNull(resolveMobileDataState(readTelephony = { null }, readSettings = { null }))
    }

    @Test
    fun settingsSwitchIsReadFromTheGlobalKey() {
        val context = app()
        Settings.Global.putInt(context.contentResolver, "mobile_data", 1)
        assertEquals(true, mobileDataFromSettings(context))
        Settings.Global.putInt(context.contentResolver, "mobile_data", 0)
        assertEquals(false, mobileDataFromSettings(context))
        Settings.Global.putString(context.contentResolver, "mobile_data", null)
        assertNull(mobileDataFromSettings(context))
    }
}
