package com.flowglass.demo.xposed

import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.SystemRuleSnapshot
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.TriggerTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleSnapshotStoreTest {

    private val logs = mutableListOf<String>()

    private fun rule(id: String, enabled: Boolean = true) = SystemRuleEntry(
        id = id,
        cmdId = 1,
        name = id,
        enabled = enabled,
        triggers = listOf(
            SystemComponentEntry(
                typeId = TriggerTypes.KEY_EVENT,
                name = "按键",
                params = mapOf("keyCode" to "24"),
            ),
        ),
    )

    private fun prefsOf(snapshot: SystemRuleSnapshot): MutableMap<String, String> {
        val raw = SystemRuleSnapshotCodec.encode(snapshot)
        return mutableMapOf(
            SystemRuleSnapshotCodec.KEY_JSON to raw,
            SystemRuleSnapshotCodec.KEY_VERSION to snapshot.version.toString(),
            SystemRuleSnapshotCodec.KEY_HASH to
                SystemRuleSnapshotCodec.hash(SystemRuleSnapshotCodec.encodeRules(snapshot.rules)),
        )
    }

    @Test
    fun appliesAValidSnapshotAndExposesRuntimeRules() {
        val store = RuleSnapshotStore()
        val applied = store.refresh(prefsOf(SystemRuleSnapshot(3, 0, listOf(rule("a"))))) { logs += it }

        assertTrue(applied)
        assertEquals(3L, store.version)
        assertEquals(1, store.currentRules.size)
        assertEquals("a", store.currentRules[0].id)
        assertEquals(24, store.currentRules[0].triggers[0].params.getValue("keyCode").toString().toIntOrNull() ?: 0)
        assertTrue(logs.any { it.contains("snapshot v=3 rules=1") })
    }

    @Test
    fun sameHashIsIgnoredWithoutParsing() {
        val store = RuleSnapshotStore()
        val prefs = prefsOf(SystemRuleSnapshot(1, 0, listOf(rule("a"))))
        store.refresh(prefs) { logs += it }
        val appliedAgain = store.refresh(prefs) { logs += it }
        assertFalse(appliedAgain)
        assertEquals(1, logs.count { it.contains("snapshot v=") })
    }

    @Test
    fun corruptPayloadKeepsThePreviousRules() {
        val store = RuleSnapshotStore()
        store.refresh(prefsOf(SystemRuleSnapshot(1, 0, listOf(rule("a"))))) { logs += it }
        val applied = store.refresh(
            mapOf(
                SystemRuleSnapshotCodec.KEY_JSON to "{broken",
                SystemRuleSnapshotCodec.KEY_HASH to "deadbeefdeadbeef",
            ),
        ) { logs += it }

        assertFalse(applied)
        assertEquals(1, store.currentRules.size)
        assertEquals("a", store.currentRules[0].id)
        assertTrue(logs.any { it.contains("rejected") })
    }

    @Test
    fun missingJsonMeansNothingToDo() {
        val store = RuleSnapshotStore()
        assertFalse(store.refresh(emptyMap()) { logs += it })
        assertTrue(store.currentRules.isEmpty())
    }

    @Test
    fun disabledRulesNeverReachTheRuntimeView() {
        val store = RuleSnapshotStore()
        store.refresh(
            prefsOf(SystemRuleSnapshot(1, 0, listOf(rule("on"), rule("off", enabled = false)))),
        ) { logs += it }
        assertEquals(1, store.currentRules.size)
        assertEquals("on", store.currentRules[0].id)
    }

    @Test
    fun retireDropsRulesEvenWhenTheStoredHashIsUnchanged() {
        val store = RuleSnapshotStore()
        val prefs = prefsOf(SystemRuleSnapshot(1, 0, listOf(rule("a"), rule("b"))))
        assertTrue(store.refresh(prefs) { logs += it })

        store.retire(setOf("a")) { logs += it }
        assertEquals(listOf("b"), store.currentRules.map { it.id })
        assertTrue("a" !in store.entryById)

        // A heartbeat with the same hash must not resurrect the retired rule.
        assertFalse(store.refresh(prefs) { logs += it })
        assertEquals(listOf("b"), store.currentRules.map { it.id })
    }

    @Test
    fun aLaterSuccessfulSnapshotClearsRetirement() {
        val store = RuleSnapshotStore()
        assertTrue(store.refresh(prefsOf(SystemRuleSnapshot(1, 0, listOf(rule("a"))))) { logs += it })
        store.retire(setOf("a")) { logs += it }
        assertEquals(0, store.currentRules.size)

        assertTrue(store.refresh(prefsOf(SystemRuleSnapshot(2, 0, listOf(rule("a"))))) { logs += it })
        assertEquals(listOf("a"), store.currentRules.map { it.id })
    }

    @Test
    fun anOlderSnapshotCannotRollBackTheAppliedVersion() {
        val store = RuleSnapshotStore()
        assertTrue(
            store.refresh(prefsOf(SystemRuleSnapshot(2, 10_000, listOf(rule("new"))))) { logs += it },
        )
        assertFalse(
            "延迟到达的旧版本不能把运行中的快照回滚",
            store.refresh(prefsOf(SystemRuleSnapshot(1, 5_000, listOf(rule("old"))))) { logs += it },
        )
        assertEquals(2L, store.version)
        assertEquals(listOf("new"), store.currentRules.map { it.id })

        // A restored backup has a lower version but a fresh timestamp; it must still apply.
        assertTrue(
            store.refresh(prefsOf(SystemRuleSnapshot(1, 20_000, listOf(rule("restored"))))) { logs += it },
        )
        assertEquals(listOf("restored"), store.currentRules.map { it.id })
    }

    @Test
    fun versionMovesWhenTheAppRepublishes() {
        val store = RuleSnapshotStore()
        store.refresh(prefsOf(SystemRuleSnapshot(1, 0, listOf(rule("a"))))) { logs += it }
        store.refresh(prefsOf(SystemRuleSnapshot(2, 0, listOf(rule("a"), rule("b"))))) { logs += it }
        assertEquals(2L, store.version)
        assertEquals(2, store.currentRules.size)
    }
}
