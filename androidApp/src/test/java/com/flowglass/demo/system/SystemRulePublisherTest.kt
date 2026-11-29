package com.flowglass.demo.system

import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.TriggerTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemRulePublisherTest {

    private class FakeSink : SystemRulePublisher.Sink {
        val values = mutableMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String) {
            values[key] = value
        }
    }

    private fun rule(id: String, keyCode: Int = 24, enabled: Boolean = true) = SystemRuleEntry(
        id = id,
        cmdId = id.hashCode().toLong(),
        name = "规则 $id",
        enabled = enabled,
        triggers = listOf(
            SystemComponentEntry(
                typeId = TriggerTypes.KEY_EVENT,
                name = "按键",
                params = mapOf("keyCode" to keyCode.toString(), "intercept" to "\"off\""),
            ),
        ),
    )

    @Test
    fun firstPublishWritesJsonHashAndVersionOne() {
        val sink = FakeSink()
        val written = SystemRulePublisher.publishInto(listOf(rule("a")), sink, nowEpochMs = 100)

        assertNotNull(written)
        assertEquals(1L, written!!.version)
        assertEquals(1, written.rules.size)
        assertNotNull(sink.values[SystemRuleSnapshotCodec.KEY_JSON])
        assertEquals("1", sink.values[SystemRuleSnapshotCodec.KEY_VERSION])
        assertEquals(16, sink.values.getValue(SystemRuleSnapshotCodec.KEY_HASH).length)
    }

    @Test
    fun identicalRulesDoNotBumpTheVersion() {
        val sink = FakeSink()
        SystemRulePublisher.publishInto(listOf(rule("a")), sink, 100)
        val second = SystemRulePublisher.publishInto(listOf(rule("a")), sink, 200)

        assertNull(second)
        assertEquals("1", sink.values[SystemRuleSnapshotCodec.KEY_VERSION])
    }

    @Test
    fun changedRulesBumpTheVersionAndPayload() {
        val sink = FakeSink()
        SystemRulePublisher.publishInto(listOf(rule("a")), sink, 100)
        val before = sink.values.getValue(SystemRuleSnapshotCodec.KEY_JSON)
        val second = SystemRulePublisher.publishInto(listOf(rule("a", keyCode = 25)), sink, 300)

        assertNotNull(second)
        assertEquals(2L, second!!.version)
        assertEquals("2", sink.values[SystemRuleSnapshotCodec.KEY_VERSION])
        assertTrue(before != sink.values.getValue(SystemRuleSnapshotCodec.KEY_JSON))
    }

    @Test
    fun corruptStoredVersionRestartsAtOne() {
        val sink = FakeSink()
        sink.values[SystemRuleSnapshotCodec.KEY_VERSION] = "not-a-number"
        val written = SystemRulePublisher.publishInto(listOf(rule("a")), sink, 100)
        assertEquals(1L, written!!.version)
    }

    @Test
    fun oversizedSnapshotIsRejectedWithoutTouchingStorage() {
        val sink = FakeSink()
        val huge = rule("a").copy(
            triggers = listOf(
                SystemComponentEntry(
                    typeId = TriggerTypes.KEY_EVENT,
                    name = "按键",
                    params = mapOf("blob" to "\"${"x".repeat(SystemRuleSnapshotCodec.MAX_CHARS)}\""),
                ),
            ),
        )
        val written = SystemRulePublisher.publishInto(listOf(huge), sink, 100)
        assertNull(written)
        assertTrue(sink.values.isEmpty())
    }

    @Test
    fun emptyRuleSetStillPublishesSoTheSystemSideCanDropOldRules() {
        val sink = FakeSink()
        val written = SystemRulePublisher.publishInto(emptyList(), sink, 100)
        assertNotNull(written)
        assertEquals(0, written!!.rules.size)
        val decoded = SystemRuleSnapshotCodec.decode(
            sink.values.getValue(SystemRuleSnapshotCodec.KEY_JSON),
        )
        assertEquals(0, decoded!!.rules.size)
    }
}
