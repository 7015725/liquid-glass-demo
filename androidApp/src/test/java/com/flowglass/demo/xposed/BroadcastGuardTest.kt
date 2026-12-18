package com.flowglass.demo.xposed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BroadcastGuardTest {
    @Test
    fun sameStateIsIgnoredUntilContentChanges() {
        val gate = ContentGate()
        assertTrue(gate.allow("enabled=true|1||true"))
        repeat(10_000) {
            assertFalse(gate.allow("enabled=true|1||true"))
        }
        assertTrue(gate.allow("enabled=false|1||true"))
        assertTrue(gate.allow("enabled=true|1||true"))
    }

    @Test
    fun messageRateIsBoundedPerContentAndRecoversAfterTheInterval() {
        val limiter = BroadcastRateLimiter(minIntervalMs = 2_000L)
        assertTrue(limiter.allow("STATE|enabled=true", 0L))
        assertFalse(limiter.allow("STATE|enabled=true", 1_999L))
        assertTrue(limiter.allow("STATE|enabled=true", 2_000L))
        assertTrue(limiter.allow("CONFIG|families=1", 2_000L))
    }

    /**
     * Simulates the exact pre-fix chain: hook receives STATE/CONFIG -> starts heartbeat ->
     * app receives heartbeat -> app refreshes config -> hook receives CONFIG. Both gates must
     * keep the loop finite even when the app keeps replying.
     */
    @Test
    fun simulatedHandshakeLoopHasABoundedMessageCount() {
        val hookState = ContentGate()
        val hookLoaded = BroadcastRateLimiter(2_000L)
        val appState = BroadcastRateLimiter(2_000L)
        val appConfig = BroadcastRateLimiter(2_000L)
        var heartbeatRunning = false
        var appSends = 0
        var hookReceives = 0
        lateinit var hook: () -> Unit
        val appOnLoaded: () -> Unit = {
            if (appState.allow("STATE|enabled=true|loaded=true", 0L)) {
                appSends++
                hook()
            }
        }
        val appOnHeartbeat: () -> Unit = {
            if (appConfig.allow("CONFIG|families=1|watched=", 0L)) {
                appSends++
                hook()
            }
        }
        hook = {
            hookReceives++
            if (hookState.allow("enabled=true|1||true")) {
                if (!heartbeatRunning) {
                    heartbeatRunning = true
                    appOnHeartbeat()
                }
                appOnLoaded()
            }
        }

        // One real handshake plus 10,000 malicious/duplicated app send attempts at the same
        // instant. The app limiter must reject every repeat, so the recursive loop stops.
        hook()
        repeat(10_000) {
            appOnLoaded()
            appOnHeartbeat()
        }

        assertTrue("app must not send a storm, was $appSends", appSends <= 4)
        assertTrue("hook loop must stay bounded, was $hookReceives", hookReceives <= 5)
    }

    @Test
    fun moduleStatusModernActivationAndClear() {
        try {
            assertFalse(ModuleStatus.isActive())
            ModuleStatus.markModern(
                apiVersion = 101,
                frameworkName = "LSPosed",
                frameworkVersion = "2.0.0",
                frameworkVersionCode = 20000L,
                scope = listOf("system", "com.flowglass.demo", "com.example.target"),
            )
            assertTrue(ModuleStatus.isActive())
            assertTrue(ModuleStatus.isModern())
            org.junit.Assert.assertEquals(101, ModuleStatus.frameworkVersion())
            org.junit.Assert.assertEquals("LSPosed", ModuleStatus.frameworkName())
            org.junit.Assert.assertEquals("2.0.0", ModuleStatus.frameworkVersionName())
            org.junit.Assert.assertEquals(20000L, ModuleStatus.frameworkVersionCode())
            org.junit.Assert.assertEquals(listOf("system", "com.flowglass.demo", "com.example.target"), ModuleStatus.scope())

            ModuleStatus.clearModern()
            assertFalse(ModuleStatus.isActive())
            assertFalse(ModuleStatus.isModern())
            org.junit.Assert.assertEquals(0, ModuleStatus.frameworkVersion())
            assertTrue(ModuleStatus.scope().isEmpty())
        } finally {
            ModuleStatus.clearModern()
        }
    }

    @Test
    fun systemTemplateRendersKnownAndKeepsUnknownOrOversizedTokens() {
        org.junit.Assert.assertEquals(
            "按下 音量上（24）",
            SystemTemplate.render("按下 {按键名称}（{按键码}）", mapOf("按键名称" to "音量上", "按键码" to 24)),
        )
        org.junit.Assert.assertEquals("{没有这个} 和 x", SystemTemplate.render("{没有这个} 和 x", emptyMap()))
        org.junit.Assert.assertEquals("键：", SystemTemplate.render("键：{按键名称2}", mapOf("按键名称2" to "")))
        org.junit.Assert.assertEquals("任务已完成", SystemTemplate.render("任务已完成", mapOf("a" to 1)))
        val long = "{" + "x".repeat(50) + "}"
        org.junit.Assert.assertEquals(long, SystemTemplate.render(long, mapOf("x" to "y")))
    }

    @Test
    fun queuedKeysMatchAndExecuteAgainstTheirOwnPublication() {
        val store = RuleSnapshotStore()
        val pending = ArrayDeque<Runnable>()
        val ran = mutableListOf<String>()
        val runtime = SystemTriggerRuntime(
            log = {}, store = store,
            actions = object : SystemActionRunner {
                override fun supports(typeId: String) = SystemActionCatalog.supports(typeId)
                override fun run(entry: com.flowglass.engine.trigger.SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome {
                    ran += entry.typeId
                    return SystemStepOutcome(true)
                }
            },
            environment = object : com.flowglass.engine.trigger.TriggerEnvironment {
                override fun zoneOffsetMinutes(atEpochMs: Long) = 0
                override fun batteryPercent(): Int? = null
                override fun isCharging() = false
                override fun isScreenOn() = true
            },
            clock = com.flowglass.engine.Clock { 1_500L },
            worker = java.util.concurrent.Executor { pending.addLast(it) },
        )
        fun publish(version: Long, keyCode: Int, action: String) {
            val rule = com.flowglass.engine.trigger.SystemRuleEntry(
                id = "same-rule", cmdId = 1, name = "fixture", enabled = true,
                triggers = listOf(com.flowglass.engine.trigger.SystemComponentEntry(com.flowglass.engine.trigger.TriggerTypes.KEY_EVENT, "按键", params = mapOf("keyCode" to "$keyCode"))),
                actions = listOf(com.flowglass.engine.trigger.SystemComponentEntry(action, "fixture")),
                executionSide = com.flowglass.engine.trigger.SystemActionWhitelist.EXECUTION_SYSTEM,
            )
            val raw = com.flowglass.engine.trigger.SystemRuleSnapshotCodec.encode(
                com.flowglass.engine.trigger.SystemRuleSnapshot(version, 1_000L + version, listOf(rule)),
            )
            assertTrue(store.refresh(mapOf(com.flowglass.engine.trigger.SystemRuleSnapshotCodec.KEY_JSON to raw)) {})
            org.junit.Assert.assertEquals(version, store.version)
        }
        fun key(code: Int) = KeyGestureTracker.KeyGesture(code, KeyGestureTracker.Kind.PLAIN, atEpochMs = 1_500L)

        publish(1L, 24, "action.vibrate")
        runtime.onKey(key(24))
        publish(2L, 25, "action.set_volume")
        runtime.onKey(key(25))
        org.junit.Assert.assertEquals(2, pending.size)
        org.junit.Assert.assertEquals(emptyList<String>(), ran)
        pending.removeFirst().run()
        org.junit.Assert.assertEquals(listOf("action.vibrate"), ran)
        pending.removeFirst().run()
        org.junit.Assert.assertEquals(listOf("action.vibrate", "action.set_volume"), ran)
    }
}
