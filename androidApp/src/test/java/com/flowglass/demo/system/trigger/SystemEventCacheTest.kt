package com.flowglass.demo.system.trigger

import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemEventCacheTest {
    @Test
    fun startEndAndCrashUpdateTheProcessState() {
        SystemEventCache.clear()
        val now = 1_000_000L
        SystemEventCache.record(SystemHookProtocol.EVENT_PROCESS_STARTED, "com.example.app", 10, now)
        assertEquals(true, SystemEventCache.isProcessRunning("com.example.app", 10, now + 1))

        SystemEventCache.record(SystemHookProtocol.EVENT_PROCESS_ENDED, "com.example.app", 10, now + 2)
        assertEquals(false, SystemEventCache.isProcessRunning("com.example.app", 10, now + 3))

        SystemEventCache.record(SystemHookProtocol.EVENT_PROCESS_STARTED, "com.example.app", 10, now + 4)
        SystemEventCache.record(SystemHookProtocol.EVENT_APP_CRASH, "com.example.app", 10, now + 5)
        assertEquals(false, SystemEventCache.isProcessRunning("com.example.app", 10, now + 6))
    }

    @Test
    fun anrDoesNotInventAProcessExit() {
        SystemEventCache.clear()
        SystemEventCache.record(SystemHookProtocol.EVENT_PROCESS_STARTED, "com.example.app", 0, 1_000)
        SystemEventCache.record(SystemHookProtocol.EVENT_APP_ANR, "com.example.app", 0, 2_000)
        assertEquals(true, SystemEventCache.isProcessRunning("com.example.app", 0, 2_001))
    }

    @Test
    fun usersAreIndependentAndStaleEntriesFailClosed() {
        SystemEventCache.clear()
        SystemEventCache.record(SystemHookProtocol.EVENT_PROCESS_STARTED, "com.example.app", 0, 10)
        SystemEventCache.record(SystemHookProtocol.EVENT_PROCESS_STARTED, "com.example.app", 10, 10)
        assertEquals(true, SystemEventCache.isProcessRunning("com.example.app", 0, 11))
        assertEquals(true, SystemEventCache.isProcessRunning("com.example.app", 10, 11))
        assertNull(SystemEventCache.isProcessRunning("com.example.app", 11, 11))
        assertNull(SystemEventCache.isProcessRunning("com.example.app", 0, 10 + 120_001))
        assertNull(SystemEventCache.isProcessRunning("com.example.app", 0, 20))
    }

    @Test
    fun sameCommandListeningOnBothSidesIsCountedOnce() {
        assertEquals(1, countListeningRules(listOf(7L), setOf(7L)))
        assertEquals(2, countListeningRules(listOf(7L, 8L), setOf(7L)))
        assertEquals(1, countListeningRules(emptyList(), setOf(7L)))
    }

    @Test
    fun httpRequestEventKeepsReceivingEndpointPort() {
        val request = HttpTriggerServer.Request("GET", "/status", "", "")
        for (port in listOf(8765, 9123)) {
            val event = request.toEvent(localPort = port, remoteAddress = "127.0.0.1")
            assertEquals(com.flowglass.engine.trigger.TriggerKinds.HTTP_REQUEST, event.kind)
            assertEquals(com.flowglass.engine.trigger.TriggerSource.HTTP, event.source)
            assertEquals("GET", event.data["http.method"])
            assertEquals("/status", event.data["http.path"])
            assertEquals("Receiving port is listener metadata", port, event.httpLocalPort)
        }
    }

    @Test
    fun logcatSourceParsesBriefLinesAndRejectsMalformedOrOversized() {
        val src = LogcatSource(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job())) { _, _, _ -> }
        val line = requireNotNull(src.parse("I/Auth( 1234): Login token success"))
        assertEquals("I", line.level)
        assertEquals("Auth", line.tag)
        assertEquals(1234, line.pid)
        assertEquals("Login token success", line.message)

        val spaced = requireNotNull(src.parse("W/Tag with space(  42): disk almost full"))
        assertEquals("Tag with space", spaced.tag)
        assertEquals(42, spaced.pid)

        assertNull(src.parse("--------- beginning of main"))
        assertNull(src.parse(""))
        assertNull(src.parse("I/Auth: missing pid"))
        assertNull(src.parse("I/Tag(1): " + "x".repeat(9_000)))
    }

    @Test
    fun bluetoothAudioPresenceTracksProfilesAndReceiverFlags() {
        val p1 = BluetoothAudioPresence()
        org.junit.Assert.assertTrue(p1.added("AA:01"))
        org.junit.Assert.assertTrue(p1.added("AA:02"))
        org.junit.Assert.assertFalse(p1.added("AA:02"))
        org.junit.Assert.assertFalse(p1.removed("AA:01"))
        org.junit.Assert.assertFalse(p1.removed("AA:02"))
        org.junit.Assert.assertTrue(p1.removed("AA:02"))

        val p2 = BluetoothAudioPresence()
        org.junit.Assert.assertTrue(p2.added("AA:01"))
        org.junit.Assert.assertFalse(p2.added("AA:01"))
        org.junit.Assert.assertFalse(p2.removed("AA:01"))
        org.junit.Assert.assertTrue(p2.removed("AA:01"))
        org.junit.Assert.assertFalse(p2.removed("AA:01"))

        p2.added("AA:01")
        p2.reset()
        org.junit.Assert.assertTrue(p2.added("AA:01"))

        assertEquals(android.content.Context.RECEIVER_EXPORTED, receiverFlags(exported = true))
        assertEquals(android.content.Context.RECEIVER_NOT_EXPORTED, receiverFlags(exported = false))
    }

    @Test
    fun cornerPriorityGateClaimsMatchingFreshSiblingEdgeOnly() {
        fun ev(kind: String, corner: String = "top_left", direction: String = "right", at: Long = 1_000L) =
            com.flowglass.engine.trigger.TriggerEvent(
                kind = kind, source = com.flowglass.engine.trigger.TriggerSource.ROOT_INPUT, atEpochMs = at,
                data = mapOf("gesture.corner" to corner, "gesture.edge" to "left", "gesture.direction" to direction, "gesture.distance" to "20"),
            )
        val g1 = CornerPriorityGate()
        g1.record(ev(com.flowglass.engine.trigger.TriggerKinds.CORNER_SWIPE), handled = true)
        org.junit.Assert.assertTrue(g1.claims(ev(com.flowglass.engine.trigger.TriggerKinds.EDGE_GESTURE, at = 1_001L)))
        org.junit.Assert.assertFalse(g1.claims(ev(com.flowglass.engine.trigger.TriggerKinds.EDGE_GESTURE, corner = "top_right", at = 1_001L)))
        org.junit.Assert.assertFalse(g1.claims(ev(com.flowglass.engine.trigger.TriggerKinds.EDGE_GESTURE, direction = "up", at = 1_001L)))
        org.junit.Assert.assertFalse(g1.claims(ev(com.flowglass.engine.trigger.TriggerKinds.EDGE_GESTURE, at = 1_400L)))

        val g2 = CornerPriorityGate()
        g2.record(ev(com.flowglass.engine.trigger.TriggerKinds.CORNER_SWIPE), handled = false)
        org.junit.Assert.assertFalse(g2.claims(ev(com.flowglass.engine.trigger.TriggerKinds.EDGE_GESTURE, at = 1_001L)))
    }
}
