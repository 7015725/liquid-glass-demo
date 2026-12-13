package com.flowglass.demo.system.log

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class DiagnosticLogCoreTest {
    @Test
    fun levelsMapExplicitlyToAndroidPriorities() {
        assertEquals(Log.VERBOSE, DiagnosticLevel.VERBOSE.androidPriority)
        assertEquals(Log.DEBUG, DiagnosticLevel.DEBUG.androidPriority)
        assertEquals(Log.INFO, DiagnosticLevel.INFO.androidPriority)
        assertEquals(Log.WARN, DiagnosticLevel.WARN.androidPriority)
        assertEquals(Log.ERROR, DiagnosticLevel.ERROR.androidPriority)
        assertTrue(DiagnosticLevel.ERROR.value > DiagnosticLevel.WARN.value)
        assertTrue(DiagnosticLevel.WARN.value > DiagnosticLevel.INFO.value)
        assertTrue(DiagnosticLevel.INFO.value > DiagnosticLevel.DEBUG.value)
        assertTrue(DiagnosticLevel.DEBUG.value > DiagnosticLevel.VERBOSE.value)
    }

    @Test
    fun channelsDefineDistinctDirectoriesAndSafeDefaults() {
        val dirs = DiagnosticChannel.entries.map { it.dirName }
        assertEquals(dirs.size, dirs.distinct().size)
        assertEquals(false, DiagnosticChannel.APP.defaultEnabled)
        assertEquals(false, DiagnosticChannel.HTTP.defaultEnabled)
        assertEquals(false, DiagnosticChannel.SCRIPT.defaultEnabled)
        assertEquals(false, DiagnosticChannel.HOOK.defaultEnabled)
        assertEquals(true, DiagnosticChannel.CRASH.defaultEnabled)
    }

    @Test
    fun formatterRendersTimestampLevelTagAndStack() {
        val line = DiagnosticLogFormatter.format(
            record = DiagnosticRecord(
                atEpochMs = 1_700_000_000_000L,
                level = DiagnosticLevel.ERROR,
                tag = "TriggerHost",
                message = "source failed",
                throwableStack = "java.lang.IllegalStateException: boom\n\tat Foo.bar(Foo.kt:1)",
            ),
            zone = TimeZone.getTimeZone("UTC"),
        )
        assertTrue(line.startsWith("2023-11-14 22:13:20.000 E/TriggerHost: source failed"))
        assertTrue(line.contains("IllegalStateException: boom"))
    }

    @Test
    fun httpEntryRoundTripsStructuredSummaryLine() {
        val entry = HttpLogEntry(
            direction = HttpDirection.OUTBOUND,
            method = "POST",
            url = "https://api.example.com/hook?token=***",
            statusCode = 200,
            durationMs = 48L,
            requestBody = "{\"ok\":true}",
            responseBody = "accepted",
        )
        val formatted = HttpLogEntry.formatMessage(entry)
        val parsed = HttpLogEntry.tryParseLine("2026-12-13 09:00:00.000 I/HTTP: $formatted")
        assertNotNull(parsed)
        assertEquals(HttpDirection.OUTBOUND, parsed?.direction)
        assertEquals("POST", parsed?.method)
        assertEquals("https://api.example.com/hook?token=***", parsed?.url)
        assertEquals(200, parsed?.statusCode)
        assertEquals(48L, parsed?.durationMs)
        assertEquals("{\"ok\":true}", parsed?.requestBody)
        assertEquals("accepted", parsed?.responseBody)
        assertNull(HttpLogEntry.tryParseLine("2026-12-13 09:00:00.000 I/App: plain text"))
    }
}
