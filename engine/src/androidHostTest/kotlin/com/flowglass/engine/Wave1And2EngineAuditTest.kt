package com.flowglass.engine

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceSink
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Wave1And2EngineAuditTest {
    private class RecordingTraceSink : TraceSink {
        val events = mutableListOf<TraceEvent>()
        override fun record(event: TraceEvent) { events += event }
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return checkNotNull(result) { "测试协程发生了非同步挂起" }.getOrThrow()
    }

    @Test
    fun emptyListAndJsonArrayInferTextListInsteadOfBooleanList() {
        assertEquals(VariableType.TEXT_LIST, VariableValues.inferType(emptyList<Any>()))
        assertEquals(VariableType.TEXT_LIST, VariableValues.inferType(emptyArray<Any>()))
        assertEquals(VariableType.TEXT_LIST, VariableValues.inferType(JsonArray(emptyList())))
    }

    @Test
    fun setNamedRoutesRunPrefixToRunScopeAndRejectsEventPrefix() {
        val rule = RuleFactory.create(RuleType.MANUAL, "run scope test")
        val scopes = RunScopes(
            rule = rule,
            initial = mapOf("event.title" to "orig"),
            globals = emptyMap(),
            globalVariableMeta = emptyMap(),
            initialOutputNames = emptySet(),
        )
        assertEquals("42", scopes.setNamed("run.temp", "42", VariableType.INT, "set", VariableScope.LOCAL, false))
        assertEquals(42L, scopes.run["temp"])
        assertFalse(scopes.ruleVars.containsKey("temp"))
        assertFalse(scopes.global.containsKey("temp"))

        assertFailsWith<IllegalArgumentException> {
            scopes.setNamed("event.title", "hack", VariableType.TEXT, "set", VariableScope.LOCAL, false)
        }
    }

    @Test
    fun secretFlagSurvivesSetNamedTypeChangeAndScriptWrites() {
        val rule = RuleFactory.create(RuleType.MANUAL, "secret preserve test").copy(
            locals = listOf(LocalVariable("pin", "text", JsonPrimitive("1234"), secret = true)),
        )
        val scopes = RunScopes(
            rule = rule,
            initial = emptyMap(),
            globals = mapOf("apiKey" to "initial-secret"),
            globalVariableMeta = mapOf("apiKey" to GlobalVariableMeta("text", "key", secret = true)),
            initialOutputNames = emptySet(),
        )
        scopes.setNamed("rule.pin", "5678", VariableType.INT, "set", VariableScope.LOCAL, true)
        assertTrue(scopes.isSecret("rule.pin"))

        scopes.setNamed("global.apiKey", "rotated-secret", VariableType.TEXT, "set", VariableScope.GLOBAL, false)
        assertTrue(scopes.isSecret("global.apiKey"))

        scopes.writeScript("global.apiKey", "script-secret")
        assertTrue(scopes.isSecret("global.apiKey"))
        assertTrue(scopes.secretValues().contains("script-secret"))
    }

    @Test
    fun secretVariableValuesAreRedactedFromActionTraceAndStepDetails() = runSuspend {
        val traceSink = RecordingTraceSink()
        val secretVal = "sk-live-super-secret-999"
        val rule = RuleFactory.create(RuleType.MANUAL, "secret redaction test").copy(
            locals = listOf(LocalVariable("mySecret", "text", JsonPrimitive(secretVal), secret = true)),
            actions = listOf(
                RuleComponent(
                    type = "action.toast",
                    params = mapOf("text" to JsonPrimitive("Bearer {rule.mySecret}")),
                ),
            ),
        )
        val registry = ComponentRegistry().apply { BuiltInComponents.all.forEach(::register) }
        val executor = RuleExecutor(
            registry = registry,
            actions = mapOf(
                "action.toast" to Action { _, component ->
                    val text = (component.params["text"] as JsonPrimitive).content
                    ActionOutcome(StepStatus.SUCCESS, "sent: $text")
                },
            ),
            cancellationCheckpoint = CancellationCheckpoint { },
            trace = traceSink,
        )
        val log = executor.run(rule, reason = "test")
        assertEquals(StepStatus.SUCCESS, log.status)
        assertFalse(
            log.steps.single().detail.contains(secretVal),
            "Step detail leaked secret: ${log.steps.single().detail}",
        )
        assertTrue(
            traceSink.events.none { ev ->
                ev.detail.contains(secretVal) ||
                    ev.params.values.any { it.contains(secretVal) }
            },
            "Trace events leaked secret: ${traceSink.events}",
        )
    }

    @Test
    fun expandShellHandlesNestedCommandSubstitutionAndEscapedBacktick() {
        val nested = ParamTemplate.expand(
            "echo \"\$(foo \"\$(bar)\" {x})\" {y}",
            mapOf("x" to "a b", "y" to "c d"),
            ParamExpansion.SHELL_QUOTED,
        )
        assertEquals(
            "FG_V1='a b'\nFG_V2='c d'\necho \"\$(foo \"\$(bar)\" \"\${FG_V1}\")\" \"\${FG_V2}\"",
            nested,
        )

        val escapedBacktick = ParamTemplate.expand(
            "echo \"\\`{x}\\\"\"",
            mapOf("x" to "hello"),
            ParamExpansion.SHELL_QUOTED,
        )
        assertEquals(
            "FG_V1='hello'\necho \"\\`\${FG_V1}\\\"\"",
            escapedBacktick,
        )
    }

    @Test
    fun triggerCountConditionDoesNotIncrementWhenEvaluatedSideEffectFree() {
        val counts = mutableMapOf<String, Long>()
        val env = object : ConditionEnvironment {
            override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
            override fun batteryPercent(): Int = 80
            override fun isCharging(): Boolean = false
            override fun isScreenOn(): Boolean = true
            override fun incrementAndReadCounter(counterKey: String, periodKey: String): Long {
                val k = "$counterKey|$periodKey"
                val next = (counts[k] ?: 0L) + 1L
                counts[k] = next
                return next
            }

            override fun readCounter(counterKey: String, periodKey: String): Long =
                counts["$counterKey|$periodKey"] ?: 0L
        }
        val cond = RuleComponent(
            type = "condition.trigger_count",
            params = mapOf(
                "period" to JsonPrimitive("day"),
                "op" to JsonPrimitive("ge"),
                "count" to JsonPrimitive(2),
            ),
        )
        val nowMs = 1_700_000_000_000L
        // Side-effect-free polling (e.g., wait_until) must never mutate the counter.
        assertFalse(Conditions.evaluate(cond, emptyMap(), env, nowMs, sideEffectFree = true))
        assertFalse(Conditions.evaluate(cond, emptyMap(), env, nowMs, sideEffectFree = true))
        assertEquals(0L, counts.values.sum())

        // Regular evaluation increments once per call.
        assertFalse(Conditions.evaluate(cond, emptyMap(), env, nowMs, sideEffectFree = false))
        assertEquals(1L, counts.values.sum())
        assertTrue(Conditions.evaluate(cond, emptyMap(), env, nowMs, sideEffectFree = false))
        assertEquals(2L, counts.values.sum())
    }

    @Test
    fun shellQuoteLexerHandlesQuotedAndUnquotedHeredocsConsistently() {
        val script = "cat <<'LITERAL' <<EXPAND\n{x}\nLITERAL\n{x}\nEXPAND\n"
        val expanded = ParamTemplate.expand(script, mapOf("x" to "val"), ParamExpansion.SHELL_QUOTED)
        assertEquals(
            "FG_V1='val'\ncat <<'LITERAL' <<EXPAND\n{x}\nLITERAL\n\${FG_V1}\nEXPAND\n",
            expanded,
        )
    }
}
