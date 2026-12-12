package com.flowglass.demo.xposed.systemui

import android.content.Context
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.xposed.HookIntent
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.method.MethodHookHmac
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemUiHookProtocolTest {
    private val now = 1_000_000L

    private fun envelope(packet: SystemUiPacket, token: String = TOKEN): String {
        val body = SystemUiPacketCodec.encodeBody(packet)
        return SystemUiPacketCodec.encodeEnvelope(body, MethodHookHmac.sign(token, body))
    }

    private fun verifier(
        onHello: (Int, Int) -> Unit = { _, _ -> },
        onEvent: (SystemUiPacket) -> Unit = {},
    ) = SystemUiEventVerifier(
        tokenProvider = { TOKEN },
        onHello = onHello,
        onHeartbeat = { _, _ -> },
        onEvent = onEvent,
        clock = { now },
    )

    @Test
    fun helloThenMonotonicEventsAreAccepted() {
        val events = mutableListOf<SystemUiPacket>()
        val verifier = verifier(onEvent = { events += it })
        assertTrue(verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0))) is SystemUiVerification.Accepted)
        assertTrue(verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 1))) is SystemUiVerification.Accepted)
        assertTrue(verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 2))) is SystemUiVerification.Accepted)
        assertEquals(2, events.size)
    }

    @Test
    fun replayedOrOutOfOrderEventIsRejected() {
        val verifier = verifier()
        verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0)))
        verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 2)))
        val replay = verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 1)))
        assertTrue(replay is SystemUiVerification.Rejected)
        assertFalse((replay as SystemUiVerification.Rejected).retryable)
    }

    @Test
    fun tamperedBodyAndWrongTokenAreRejected() {
        val packet = envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0))
        val body = SystemUiPacketCodec.decodeEnvelope(packet).first
        val tamperedBody = body.replace("\"harness\"", "\"other\"")
        val tampered = SystemUiPacketCodec.encodeEnvelope(tamperedBody, MethodHookHmac.sign(TOKEN, body))
        assertTrue(verifier().verify(tampered) is SystemUiVerification.Rejected)
        assertTrue(
            verifier().verify(
                envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0), token = "wrong"),
            ) is SystemUiVerification.Rejected,
        )
    }

    @Test
    fun staleTimestampIsRejected() {
        val verifier = verifier()
        val stale = SystemUiPacket(
            type = SystemUiProtocol.TYPE_HELLO,
            session = "s",
            seq = 0,
            atEpochMs = now - SystemUiProtocol.MAX_CLOCK_SKEW_MS - 1,
        )
        assertTrue(verifier.verify(envelope(stale)) is SystemUiVerification.Rejected)
    }

    @Test
    fun helloSwitchesSessionAndRejectsPacketsFromThePreviousOne() {
        val verifier = verifier()
        assertTrue(
            verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0, session = "old")))
                is SystemUiVerification.Accepted,
        )
        assertTrue(
            verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 1, session = "old")))
                is SystemUiVerification.Accepted,
        )
        assertTrue(
            verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0, session = "new")))
                is SystemUiVerification.Accepted,
        )
        assertTrue(
            verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 2, session = "old")))
                is SystemUiVerification.Rejected,
        )
        assertTrue(
            verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_EVENT, seq = 1, session = "new")))
                is SystemUiVerification.Accepted,
        )
    }

    @Test
    fun oversizedBodyIsRejectedBeforeParsing() {
        val body = "{\"pad\":\"" + "x".repeat(SystemUiProtocol.MAX_BODY_CHARS) + "\"}"
        val envelope = SystemUiPacketCodec.encodeEnvelope(body, MethodHookHmac.sign(TOKEN, body))
        assertTrue(verifier().verify(envelope) is SystemUiVerification.Rejected)
    }

    @Test
    fun unknownKindIsRejected() {
        val verifier = verifier()
        verifier.verify(envelope(packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0)))
        val bad = packet(type = SystemUiProtocol.TYPE_EVENT, seq = 1, kind = "bogus")
        assertTrue(verifier.verify(envelope(bad)) is SystemUiVerification.Rejected)
    }

    @Test
    fun shadeCandidatesCoverAndroid14And15EntryPoints() {
        val methods = SystemUiHookCandidates.shade.map { it.methodName }.toSet()
        assertTrue("onShadeExpansionFullyChanged" in methods)
        assertTrue("onShadeOrQsExpanded" in methods)
    }

    @Test
    fun candidatesAreReadOnlyAndUnique() {
        assertTrue(SystemUiHookCandidates.all.all { it.intent == HookIntent.OBSERVE })
        assertTrue(SystemUiHookCandidates.all.all { !it.interceptAllowed })
        assertEquals(
            SystemUiHookCandidates.all.size,
            SystemUiHookCandidates.all.map { it.label }.toSet().size,
        )
        assertTrue(SystemUiHookCandidates.all.any { it.family == SystemHookFamily.QS_TILE })
        assertTrue(SystemUiHookCandidates.all.any { it.family == SystemHookFamily.SHADE })
        assertTrue(SystemUiHookCandidates.all.any { it.family == SystemHookFamily.KEYGUARD })
    }

    @Test
    fun settingsTokenIsStableAndAuthoredToRemotePrefsGroup() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        context.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val first = SystemUiSettings.ensureToken(context)
        val second = SystemUiSettings.ensureToken(context)
        assertNotNull(first)
        assertTrue(first.isNotBlank())
        assertEquals(first, second)
        assertEquals(first, SystemUiSettings.token(context))
    }

    @Test
    fun hooksAreEnabledByDefaultWithoutAnAppSwitch() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        context.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        assertTrue(SystemHookSettings.isEnabled(context))
        assertTrue(SystemUiSettings.isEnabled(context))
    }

    @Test
    fun legacyPersistedOffIsClearedOnUpgrade() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        context.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", false).commit()
        context.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(SystemUiProtocol.KEY_ENABLED, false).commit()
        SystemHookSettings.migrateToAutoEnabled(context)
        SystemUiSettings.migrateToAutoEnabled(context)
        assertTrue(SystemHookSettings.isEnabled(context))
        assertTrue(SystemUiSettings.isEnabled(context))
    }

    @Test
    fun supportedMaskCoversKeyguardWithoutAdvertisingOtherFrameworkFamilies() {
        assertTrue(SystemUiSettings.supportedMask and SystemHookFamily.QS_TILE.mask != 0)
        assertTrue(SystemUiSettings.supportedMask and SystemHookFamily.SHADE.mask != 0)
        assertTrue(SystemUiSettings.supportedMask and SystemHookFamily.KEYGUARD.mask != 0)
        assertFalse(SystemUiSettings.supportedMask and SystemHookFamily.PROCESS.mask != 0)
    }

    @Test
    fun replayingSeenHelloSessionIsRejected() {
        val verifier = verifier()
        val firstHello = packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0L, session = "session-replay")
        assertTrue(verifier.verify(envelope(firstHello)) is SystemUiVerification.Accepted)
        val duplicateHello = packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0L, session = "session-replay")
        assertTrue(verifier.verify(envelope(duplicateHello)) is SystemUiVerification.Rejected)
    }

    @Test
    fun heartbeatPacketsAdvanceSeqAndKeepStatusFresh() {
        val heartbeats = mutableListOf<Pair<Int, Int>>()
        val verifier = SystemUiEventVerifier(
            tokenProvider = { TOKEN },
            onHello = { _, _ -> },
            onHeartbeat = { hooks, families -> heartbeats += hooks to families },
            onEvent = {},
            clock = { now },
        )
        assertTrue(
            verifier.verify(
                envelope(
                    packet(type = SystemUiProtocol.TYPE_HELLO, seq = 0L, session = "hb-session")
                        .copy(hooks = 3, families = SystemHookFamily.SHADE.mask),
                ),
            ) is SystemUiVerification.Accepted,
        )
        assertTrue(
            verifier.verify(
                envelope(
                    packet(type = SystemUiProtocol.TYPE_HEARTBEAT, seq = 1L, session = "hb-session")
                        .copy(hooks = 3, families = SystemHookFamily.SHADE.mask),
                ),
            ) is SystemUiVerification.Accepted,
        )
        // Replayed heartbeat seq must be rejected.
        assertTrue(
            verifier.verify(
                envelope(
                    packet(type = SystemUiProtocol.TYPE_HEARTBEAT, seq = 1L, session = "hb-session")
                        .copy(hooks = 3, families = SystemHookFamily.SHADE.mask),
                ),
            ) is SystemUiVerification.Rejected,
        )
        // Wrong session heartbeat must be rejected.
        assertTrue(
            verifier.verify(
                envelope(
                    packet(type = SystemUiProtocol.TYPE_HEARTBEAT, seq = 2L, session = "other-session"),
                ),
            ) is SystemUiVerification.Rejected,
        )
        assertEquals(listOf(3 to SystemHookFamily.SHADE.mask), heartbeats)
    }

    private fun packet(
        type: String,
        seq: Long,
        session: String = "session-1",
        kind: String = SystemUiProtocol.KIND_QS_TILE,
    ) = SystemUiPacket(
        type = type,
        session = session,
        seq = seq,
        atEpochMs = now,
        kind = kind,
        label = "harness",
        state = "expanded",
    )

    private companion object {
        const val TOKEN = "test-token-with-enough-entropy"
    }
}
