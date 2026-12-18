package com.flowglass.demo.xposed.method

import com.flowglass.engine.methodhook.MethodHookSpec
import com.flowglass.engine.methodhook.MethodHookStatus
import com.flowglass.engine.methodhook.MethodHookVariables
import com.flowglass.engine.methodhook.MethodHookWireEnvelope
import com.flowglass.engine.methodhook.MethodHookWireJson
import com.flowglass.engine.methodhook.MethodHookWirePacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MethodHookEventVerifierTest {
    private var now = 100_000L
    private val spec = MethodHookSpec(
        id = "h1",
        packageName = "com.example.target",
        userId = 0,
        className = "com.example.Target",
        methodName = "run",
    )
    private val token = "secret-token"
    private var events = 0
    private var statuses = 0
    private val verifier = MethodHookEventVerifier(
        specFor = { if (it == spec.id) spec else null },
        tokenFor = { if (it == spec.id) token else null },
        onEvent = { _, _ -> events++ },
        onStatus = { statuses++ },
        clock = { now },
    )
    private val caller = MethodHookCaller(10_001, 0, setOf("com.example.target"))
    private val guard = MethodHookReplayGuard { now }

    private fun packet(
        type: String,
        seq: Long,
        session: String = "session",
        timestamp: Long = now,
        variables: Map<String, String> = emptyMap(),
        status: String? = null,
        packetToken: String = token,
        packetBody: ((String) -> String)? = null,
    ): String {
        val envelope = MethodHookWireEnvelope(
            hookId = spec.id,
            packageName = spec.packageName,
            userId = spec.userId,
            processName = "com.example.target",
            session = session,
            seq = seq,
            timestamp = timestamp,
            type = type,
            variables = variables,
            status = status,
        )
        val body = MethodHookWireJson.encodeEnvelope(envelope)
        val signedBody = packetBody?.invoke(body) ?: body
        return MethodHookWireJson.encodePacket(
            MethodHookWirePacket(
                hookId = spec.id,
                body = signedBody,
                mac = MethodHookHmac.sign(packetToken, signedBody),
            )
        )
    }

    @Test
    fun helloThenSignedEventIsAcceptedAndStatusIsReported() {
        assertTrue(verifier.verify(caller, packet(MethodHookWireEnvelope.TYPE_HELLO, 0), guard)
            is MethodHookVerification.Accepted)
        assertTrue(verifier.verify(
            caller,
            packet(MethodHookWireEnvelope.TYPE_EVENT, 1, variables = mapOf(MethodHookVariables.APP to spec.packageName)),
            guard,
        ) is MethodHookVerification.Accepted)
        assertEquals(1, events)

        assertTrue(verifier.verify(
            caller,
            packet(MethodHookWireEnvelope.TYPE_INSTALL, 2, status = MethodHookStatus.INSTALLED),
            guard,
        ) is MethodHookVerification.Accepted)
        assertEquals(1, statuses)
    }

    @Test
    fun wrongCallerMacAndUnknownVariablesAreRejected() {
        assertTrue(verifier.verify(caller, packet(MethodHookWireEnvelope.TYPE_HELLO, 0), guard)
            is MethodHookVerification.Accepted)
        assertTrue(verifier.verify(
            MethodHookCaller(10_002, 0, setOf("com.example.other")),
            packet(MethodHookWireEnvelope.TYPE_EVENT, 1),
            guard,
        ) is MethodHookVerification.Rejected)
        assertTrue(verifier.verify(
            caller,
            packet(MethodHookWireEnvelope.TYPE_EVENT, 1, packetToken = "wrong"),
            guard,
        ) is MethodHookVerification.Rejected)
        assertTrue(verifier.verify(
            caller,
            packet(MethodHookWireEnvelope.TYPE_EVENT, 1, variables = mapOf("未声明" to "x")),
            guard,
        ) is MethodHookVerification.Rejected)
    }

    @Test
    fun replayAndOutOfOrderSequenceAreRejected() {
        assertTrue(verifier.verify(caller, packet(MethodHookWireEnvelope.TYPE_HELLO, 0), guard)
            is MethodHookVerification.Accepted)
        val first = packet(MethodHookWireEnvelope.TYPE_EVENT, 1)
        assertTrue(verifier.verify(caller, first, guard) is MethodHookVerification.Accepted)
        assertTrue(verifier.verify(caller, first, guard) is MethodHookVerification.Rejected)
        now += 1
        assertTrue(verifier.verify(caller, packet(MethodHookWireEnvelope.TYPE_EVENT, 1), guard)
            is MethodHookVerification.Rejected)
    }

    @Test
    fun hmacSignatureAndCallerValidation() {
        val mac = MethodHookHmac.sign("test-token-32-bytes", """{"hookId":"h1","seq":1}""")
        assertTrue(mac.isNotBlank())
        assertTrue(MethodHookHmac.verify("test-token-32-bytes", """{"hookId":"h1","seq":1}""", mac))
        assertFalse(MethodHookHmac.verify("test-token-32-bytes", """{"hookId":"h1","seq":1} """, mac))
        assertFalse(MethodHookHmac.verify("test-token-32-bytes-x", """{"hookId":"h1","seq":1}""", mac))
        assertFalse(MethodHookHmac.verify("test-token-32-bytes", """{"hookId":"h1","seq":1}""", mac.dropLast(1) + "A"))
        assertFalse(MethodHookHmac.verify("", """{"hookId":"h1","seq":1}""", mac))
        assertFalse(MethodHookHmac.verify("test-token-32-bytes", """{"hookId":"h1","seq":1}""", ""))

        assertTrue(MethodHookCallerValidator.matches(MethodHookCaller(10001, 0, setOf("com.example.target")), spec))
        assertFalse(MethodHookCallerValidator.matches(MethodHookCaller(10001, 10, setOf("com.example.target")), spec))
        assertFalse(MethodHookCallerValidator.matches(MethodHookCaller(10001, 0, setOf("com.example.other")), spec))
        assertFalse(MethodHookCallerValidator.matches(MethodHookCaller(-1, 0, emptySet()), spec))
    }

    @Test
    fun replayGuardEnforcesSessionsWindowAndBound() {
        var t = 10_000L
        val g = MethodHookReplayGuard { t }
        val key = MethodHookReplayGuard.Key("h1", "com.example", 0, "com.example")
        assertFalse(g.accept(key, "s1", 1, t))
        assertTrue(g.hello(key, "s1", t))
        assertTrue(g.accept(key, "s1", 1, t))
        assertFalse(g.accept(key, "s1", 1, t))
        assertFalse(g.accept(key, "s1", 0, t))
        t += 1
        assertTrue(g.accept(key, "s1", 2, t))
        assertFalse(g.accept(key, "s2", 3, t))

        assertFalse(g.hello(key, "new", t))
        t += 1
        assertTrue(g.hello(key, "new", t))
        assertTrue(g.accept(key, "new", 1, t))
        assertFalse(g.accept(key, "s1", 3, t))

        val windowGuard = MethodHookReplayGuard { 1_000_000L }
        assertFalse(windowGuard.hello(key, "s1", 1_000_000L - 300_001L))
        assertTrue(windowGuard.hello(key, "s1", 1_000_000L - 10_000L))

        val boundedGuard = MethodHookReplayGuard { 1_000_000L }
        for (i in 0 until 600) {
            assertTrue(boundedGuard.hello(MethodHookReplayGuard.Key("h$i", "com.example", 0, "proc"), "s$i", 1_000_000L))
        }
        val statesField = MethodHookReplayGuard::class.java.getDeclaredField("states").apply { isAccessible = true }
        val map = statesField.get(boundedGuard) as Map<*, *>
        assertTrue("states map must stay bounded, was ${map.size}", map.size <= 512)
    }

    @Test
    fun rateLimiterRefillsAndIsolatesHooks() {
        var t = 0L
        val limiter = MethodHookRateLimiter(maxPerMinute = 60, burst = 2, clock = { t })
        assertTrue(limiter.tryAcquire())
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        assertEquals(1, limiter.suppressed())
        t = 999L
        assertFalse(limiter.tryAcquire())
        t = 1_000L
        assertTrue(limiter.tryAcquire())
        assertEquals(2, limiter.suppressed())

        t = 0L
        val first = MethodHookRateLimiter(60, 1, clock = { t })
        val second = MethodHookRateLimiter(60, 1, clock = { t })
        assertTrue(first.tryAcquire())
        assertFalse(first.tryAcquire())
        assertTrue(second.tryAcquire())
        t = 1_000L
        assertTrue(first.tryAcquire())
    }

    @Test
    fun ingressLimiterBudgetsAndRuntimeSpecCacheRefresh() {
        var t = 1_000L
        val limiter = MethodHookIngressLimiter(clock = { t })
        var accepted = 0
        repeat(3_000) { if (limiter.tryAcquire("uid:10001", 2_400)) accepted++ }
        assertEquals(600, accepted)
        var hookAccepted = 0
        repeat(5_000) { if (limiter.tryAcquire("hook", 4_800)) hookAccepted++ }
        assertEquals(1_200, hookAccepted)
        assertTrue(limiter.suppressed() > 0)

        var published: List<com.flowglass.engine.methodhook.MethodHookRuntimeHook> = emptyList()
        val cache = RuntimeSpecCache(
            load = { com.flowglass.engine.methodhook.MethodHookRuntimeConfig(hooks = published) },
            ttlMs = 60_000,
            refreshGapMs = 1_000,
            clock = { t },
        )
        org.junit.Assert.assertNull(cache.spec(spec.id))
        published = listOf(com.flowglass.engine.methodhook.MethodHookRuntimeHook(spec, "token"))
        org.junit.Assert.assertNull(cache.spec(spec.id))
        t += 1_001
        org.junit.Assert.assertNotNull(cache.spec(spec.id))
        assertFalse(cache.spec("call-9-9") != null)
    }

    @Test
    fun variableContractAcceptsAllDeclaredExtractionsAndTrimmedNames() {
        val extractions = (1..36).map {
            com.flowglass.engine.methodhook.MethodExtraction(
                name = "v$it",
                source = com.flowglass.engine.methodhook.MethodExtractionSource.ARGUMENT,
                argIndex = it - 1,
                path = "",
            )
        }
        val manySpec = spec.copy(id = "h-vars", extractions = extractions)
        var received: Map<String, String> = emptyMap()
        val v = MethodHookEventVerifier(
            specFor = { if (it == manySpec.id) manySpec else null },
            tokenFor = { token },
            onEvent = { _, vars -> received = vars },
            onStatus = {},
            clock = { now },
        )
        val g = MethodHookReplayGuard { now }
        fun signed(type: String, seq: Long, vars: Map<String, String> = emptyMap()): String {
            val body = MethodHookWireJson.encodeEnvelope(
                MethodHookWireEnvelope(
                    hookId = manySpec.id, packageName = manySpec.packageName, userId = manySpec.userId,
                    processName = "com.example.target", session = "session", seq = seq,
                    timestamp = now, type = type, variables = vars,
                )
            )
            return MethodHookWireJson.encodePacket(MethodHookWirePacket(manySpec.id, body, MethodHookHmac.sign(token, body)))
        }
        val vars = linkedMapOf<String, String>()
        MethodHookVariables.reserved.forEach { vars[it] = "x" }
        extractions.forEach { vars[it.name] = "1" }
        assertTrue(v.verify(caller, signed(MethodHookWireEnvelope.TYPE_HELLO, 0), g) is MethodHookVerification.Accepted)
        assertTrue(v.verify(caller, signed(MethodHookWireEnvelope.TYPE_EVENT, 1, vars), g) is MethodHookVerification.Accepted)
        assertEquals(vars.size, received.size)

        val paddedSpec = spec.copy(
            id = "h-vars",
            extractions = listOf(
                com.flowglass.engine.methodhook.MethodExtraction(
                    name = "  count  ",
                    source = com.flowglass.engine.methodhook.MethodExtractionSource.RESULT,
                    path = "",
                )
            ),
        )
        val v2 = MethodHookEventVerifier(
            specFor = { if (it == paddedSpec.id) paddedSpec else null },
            tokenFor = { token },
            onEvent = { _, m -> received = m },
            onStatus = {},
            clock = { now },
        )
        val g2 = MethodHookReplayGuard { now }
        assertTrue(v2.verify(caller, signed(MethodHookWireEnvelope.TYPE_HELLO, 0), g2) is MethodHookVerification.Accepted)
        assertTrue(
            v2.verify(caller, signed(MethodHookWireEnvelope.TYPE_EVENT, 1, mapOf(MethodHookVariables.APP to "com.example.target", "count" to "7")), g2)
                is MethodHookVerification.Accepted
        )
        assertEquals("7", received["count"])
    }
    @Test
    fun aFloodingTargetIsStoppedByTheHostIngressLimit() {
        assertTrue(verifier.verify(caller, packet(MethodHookWireEnvelope.TYPE_HELLO, 0), guard)
            is MethodHookVerification.Accepted)
        var accepted = 0
        var limited = 0
        // 默认 spec 60/分 × 8 个进程 = 480/分，突发 120：hello 占 1 个后事件能过 119 个。
        for (seq in 1..200L) {
            when (val result = verifier.verify(
                caller,
                packet(MethodHookWireEnvelope.TYPE_EVENT, seq,
                    variables = mapOf(MethodHookVariables.APP to spec.packageName)),
                guard,
            )) {
                is MethodHookVerification.Accepted -> accepted++
                is MethodHookVerification.Rejected -> {
                    assertTrue("意外的拒绝原因：" + result.reason, result.reason.contains("限流"))
                    // 限流是终态：目标端必须把包出队，不能保留队首无限重试。
                    assertTrue("限流应标记为不可重试", !result.retryable)
                    limited++
                }
            }
        }
        // hello 也消耗一个令牌，所以 120 个突发额度里事件只拿到 119 个。
        assertEquals(119, accepted)
        assertEquals(81, limited)
        assertEquals(119, events)
    }
    @Test
    fun aWrongCallerCannotDrainTheBudgetOfTheRealTarget() {
        val intruder = MethodHookCaller(20_002, 0, setOf("com.example.other"))
        repeat(200) { seq ->
            assertTrue(
                verifier.verify(
                    intruder,
                    packet(MethodHookWireEnvelope.TYPE_EVENT, seq.toLong(),
                        variables = mapOf(MethodHookVariables.APP to spec.packageName)),
                    guard,
                ) is MethodHookVerification.Rejected
            )
        }
        assertTrue(verifier.verify(caller, packet(MethodHookWireEnvelope.TYPE_HELLO, 0), guard)
            is MethodHookVerification.Accepted)
        assertTrue(verifier.verify(
            caller,
            packet(MethodHookWireEnvelope.TYPE_EVENT, 1,
                variables = mapOf(MethodHookVariables.APP to spec.packageName)),
            guard,
        ) is MethodHookVerification.Accepted)
    }
    @Test
    fun anUnknownHookIdDropsEventsButLetsHelloRetry() {
        val event = MethodHookWireJson.encodePacket(
            MethodHookWirePacket(
                hookId = "call-9-9",
                body = MethodHookWireJson.encodeEnvelope(
                    MethodHookWireEnvelope(
                        hookId = "call-9-9",
                        packageName = spec.packageName,
                        userId = spec.userId,
                        processName = "com.example.target",
                        session = "session",
                        seq = 1,
                        timestamp = now,
                        type = MethodHookWireEnvelope.TYPE_EVENT,
                    )
                ),
                mac = "00",
            )
        )
        val eventResult = verifier.verify(caller, event, guard) as MethodHookVerification.Rejected
        assertFalse("未知 hook 的事件不该重试", eventResult.retryable)

        val hello = MethodHookWireJson.encodePacket(
            MethodHookWirePacket(
                hookId = "call-9-9",
                body = MethodHookWireJson.encodeEnvelope(
                    MethodHookWireEnvelope(
                        hookId = "call-9-9",
                        packageName = spec.packageName,
                        userId = spec.userId,
                        processName = "com.example.target",
                        session = "session",
                        seq = 0,
                        timestamp = now,
                        type = MethodHookWireEnvelope.TYPE_HELLO,
                    )
                ),
                mac = "00",
            )
        )
        val helloResult = verifier.verify(caller, hello, guard) as MethodHookVerification.Rejected
        assertTrue("未知 hook 的 hello 必须允许重试，否则进程永久失联", helloResult.retryable)
    }
}
