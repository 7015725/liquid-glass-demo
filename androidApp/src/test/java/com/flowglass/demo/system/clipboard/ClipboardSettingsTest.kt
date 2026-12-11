package com.flowglass.demo.system.clipboard

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardSettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @org.junit.Before
    fun clearPreferences() {
        context.getSharedPreferences(ClipboardSettings.PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun defaultsAreOnSevenDaysAndFiveThousandRows() {
        val settings = ClipboardSettings(context)
        assertTrue(settings.enabled)
        assertTrue(settings.mergeDuplicates)
        assertEquals(emptySet<String>(), settings.ignoredPackages)
        assertEquals(7, settings.retentionDays)
        assertEquals(5_000, settings.maxEntries)
    }

    @Test
    fun valuesPersistAndAreClamped() {
        val settings = ClipboardSettings(context)
        settings.enabled = false
        settings.mergeDuplicates = false
        settings.ignoredPackages = setOf("com.keepass.app", " ", "com.bank.app")
        runBlocking { settings.changeRetention(200, shownDays = settings.retentionDays) }
        settings.maxEntries = 10
        assertEquals(false, settings.enabled)
        assertEquals(false, settings.mergeDuplicates)
        assertEquals(setOf("com.keepass.app", "com.bank.app"), settings.ignoredPackages)
        assertTrue(settings.isPackageIgnored("com.keepass.app"))
        assertEquals(false, settings.isPackageIgnored(""))
        assertEquals(90, settings.retentionDays)
        assertEquals(100, settings.maxEntries)
    }
}
