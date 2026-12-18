package com.flowglass.demo.xposed

import com.flowglass.demo.R
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Properties

/**
 * Pins the modern module metadata that LSPosed reads at install time. These files are not
 * Android resources, so a plain JVM resource lookup is enough for module.prop and scope.list;
 * the legacy xposedscope array is checked through Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XposedModuleMetadataTest {
    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "missing classpath resource $name"
        }.bufferedReader().use { it.readText() }

    @Test
    fun modernModuleTargetsApi102AndKeepsApi101Compatibility() {
        val properties = Properties().apply {
            resource("META-INF/xposed/module.prop").reader().use { load(it) }
        }
        assertEquals("101", properties.getProperty("minApiVersion"))
        assertEquals("102", properties.getProperty("targetApiVersion"))
        assertEquals("false", properties.getProperty("staticScope"))
        assertEquals("false", properties.getProperty("autoHotReload"))
    }

    @Test
    fun scopeListRecommendsSystemAndSystemUi() {
        val scopes = resource("META-INF/xposed/scope.list")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        assertEquals(scopes.distinct(), scopes)
        assertTrue(scopes.contains(SystemUiProtocol.APP_PACKAGE))
        assertTrue(scopes.contains("system"))
        assertTrue(scopes.contains(SystemUiProtocol.SYSTEM_UI_PACKAGE))
    }

    @Test
    fun legacyScopeArrayAlsoContainsSystemUi() {
        val context = RuntimeEnvironment.getApplication()
        val scopes = context.resources.getStringArray(R.array.xposed_scope).toList()
        assertTrue(scopes.contains("android"))
        assertTrue(scopes.contains(SystemUiProtocol.SYSTEM_UI_PACKAGE))
    }

    @Test
    fun systemBootPingSendsExplicitBroadcastToBootReceiver() {
        val intent = SystemBootPing.intent()
        org.junit.Assert.assertNotNull(intent.component)
        assertEquals("com.flowglass.demo", intent.component?.packageName)
        assertEquals("com.flowglass.demo.system.trigger.SystemBootReceiver", intent.component?.className)
        assertEquals("com.flowglass.demo.SYSTEM_BOOT", intent.action)

        val app = RuntimeEnvironment.getApplication()
        assertTrue(SystemBootPing.start(app))
        assertEquals(null, org.robolectric.Shadows.shadowOf(app).nextStartedService)
        val ping = org.robolectric.Shadows.shadowOf(app).broadcastIntents.lastOrNull { it.action == SystemBootPing.ACTION_BOOT }
        org.junit.Assert.assertNotNull(ping)
        assertEquals(SystemBootPing.RECEIVER, ping?.component?.className)
    }

    @Test
    fun systemHookArgumentsLocateKeyguardAndPlaybackStateAcrossAndroidVersions() {
        assertEquals(true, SystemHookArguments.keyguardShowing(arrayOf<Any?>(true, false)))
        assertEquals(true, SystemHookArguments.keyguardShowing(arrayOf<Any?>(0, true, false)))
        assertEquals(false, SystemHookArguments.keyguardShowing(arrayOf<Any?>(0, false, true)))
        org.junit.Assert.assertNull(SystemHookArguments.keyguardShowing(arrayOf<Any?>(0, 1)))
        org.junit.Assert.assertNull(SystemHookArguments.keyguardShowing(emptyArray()))

        val state = android.media.session.PlaybackState.Builder()
            .setState(android.media.session.PlaybackState.STATE_PLAYING, 1_000L, 1f)
            .build()
        assertEquals(state, SystemHookArguments.playbackState(arrayOf<Any?>(Any(), state, true)))
        assertEquals(
            state,
            SystemHookArguments.playbackState(arrayOf<Any?>(Any(), false), Any()) { _, name ->
                if (name == "getPlaybackState") state else null
            },
        )
        org.junit.Assert.assertNull(SystemHookArguments.playbackState(arrayOf<Any?>(Any(), false), null) { _, _ -> state })
        assertTrue(SystemHookArguments.playbackState(arrayOf<Any?>(state)) === state)
    }

    @Test
    fun clipboardHookPayloadReaderParsesAndTruncatesAcrossAndroidSignatures() {
        val p1 = ClipboardHookPayloadReader.read(arrayOf<Any?>(android.content.ClipData.newPlainText("标签", "内容"), "com.android.chrome", "attribution", 10, 0))!!
        assertEquals("内容", p1.text)
        assertEquals("com.android.chrome", p1.packageName)
        assertEquals(10, p1.userId)
        assertEquals("text/plain", p1.mimeType)

        val p2 = ClipboardHookPayloadReader.read(arrayOf<Any?>(android.content.ClipData.newPlainText("旧版", "hello"), "com.android.chrome", 10))!!
        assertEquals("com.android.chrome", p2.packageName)
        assertEquals(10, p2.userId)

        org.junit.Assert.assertNull(ClipboardHookPayloadReader.read(arrayOf<Any?>(android.content.ClipData.newPlainText("空", ""))))
        org.junit.Assert.assertNull(ClipboardHookPayloadReader.read(emptyArray()))

        val longPayload = ClipboardHookPayloadReader.read(arrayOf<Any?>(android.content.ClipData.newPlainText("长", "x".repeat(40_000)), "com.a", 0))!!
        assertEquals(ClipboardHookPayloadReader.MAX_TEXT_CHARS, longPayload.text.length)

        val candidate = SystemHookCandidates.clipboard.single()
        assertEquals(SystemHookFamily.CLIPBOARD, candidate.family)
        assertEquals(SystemHookProtocol.EVENT_CLIPBOARD_CHANGED, candidate.kind)
        assertEquals("com.android.server.clipboard.ClipboardService\$ClipboardImpl", candidate.className)
    }
}
