package com.flowglass.engine

import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceSink
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorkflowUsabilityEngineTest {

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return checkNotNull(result) { "测试协程发生了非同步挂起" }.getOrThrow()
    }

    @Test
    fun secretFlagRoundTripsInRuleJsonAndOmitsFalseByDefault() {
        val doc = RuleDocument(
            rules = listOf(
                Rule(
                    id = "r1",
                    name = "密钥测试",
                    type = RuleType.MANUAL,
                    locals = listOf(
                        LocalVariable("api_token", "text", JsonPrimitive("sk-live-123"), secret = true),
                        LocalVariable("plain_note", "text", JsonPrimitive("hello"), secret = false),
                    ),
                ),
            ),
            globalMeta = mapOf(
                "g_secret" to GlobalVariableMeta(type = "text", note = "密钥", secret = true),
                "g_public" to GlobalVariableMeta(type = "text", note = "普通", secret = false),
            ),
        )
        val encoded = RuleJson.encode(doc)
        assertTrue(encoded.contains("\"secret\":true"))
        val decoded = RuleJson.decode(encoded)
        val locals = decoded.rules.single().locals.associateBy { it.name }
        assertTrue(locals.getValue("api_token").secret)
        assertFalse(locals.getValue("plain_note").secret)
        assertTrue(decoded.globalMeta.getValue("g_secret").secret)
        assertFalse(decoded.globalMeta.getValue("g_public").secret)
    }

    @Test
    fun setVarRedactsSecretVariableValuesInStepDetailAndTrace() {
        val registry = BuiltInComponents.registry()
        val traceEvents = mutableListOf<TraceEvent>()
        val traceSink = object : TraceSink {
            override fun record(event: TraceEvent) {
                traceEvents += event
            }
        }
        val recordedToast = mutableListOf<String>()
        val executor = RuleExecutor(
            registry = registry,
            actions = mapOf(
                "action.toast" to Action { _, comp ->
                    recordedToast += comp.params["text"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
                    ActionOutcome(StepStatus.SUCCESS, "ok")
                },
            ),
            cancellationCheckpoint = CancellationCheckpoint {},
            trace = traceSink,
        )
        val rule = Rule(
            id = "secret_rule",
            name = "敏感变量脱敏测试",
            type = RuleType.MANUAL,
            locals = listOf(
                LocalVariable("token", "text", JsonPrimitive(""), secret = true),
            ),
            actions = listOf(
                RuleComponent(
                    type = "action.set_var",
                    params = mapOf(
                        "name" to JsonPrimitive("token"),
                        "type" to JsonPrimitive("text"),
                        "value" to JsonPrimitive("super-secret-xyz-999"),
                        "scope" to JsonPrimitive("local"),
                    ),
                ),
                RuleComponent(
                    type = "action.toast",
                    params = mapOf("text" to JsonPrimitive("{token}")),
                ),
            ),
        )
        val log = runSuspend { executor.run(rule, "手动执行") }
        assertEquals(StepStatus.SUCCESS, log.status, "Unexpected failure: ${log.detail}")
        // Runtime expansion still receives the real secret value.
        assertEquals(listOf("super-secret-xyz-999"), recordedToast)
        // Step log detail and trace events must NEVER contain the raw secret value.
        val setVarStep = log.steps.first { it.componentType == "action.set_var" }
        assertFalse(setVarStep.detail.contains("super-secret-xyz-999"), "Step detail leaked secret: ${setVarStep.detail}")
        assertTrue(setVarStep.detail.contains("***"), "Expected masked marker in detail: ${setVarStep.detail}")
        assertTrue(
            traceEvents.none { ev -> ev.detail.contains("super-secret-xyz-999") || ev.message.contains("super-secret-xyz-999") },
            "Trace sink leaked secret value",
        )
    }

    @Test
    fun runRulePublishesResultAndOkOutputs() {
        val registry = BuiltInComponents.registry()
        val observed = mutableListOf<String>()
        val caller = object : RuleCaller {
            override suspend fun call(
                ruleId: String,
                depth: Int,
                budget: RunBudget,
                variables: Map<String, Any?>,
            ): ActionOutcome = ActionOutcome(StepStatus.SUCCESS, "子规则完成：$ruleId")

            override fun launch(
                ruleId: String,
                depth: Int,
                variables: Map<String, Any?>,
            ): ActionOutcome = ActionOutcome(StepStatus.SUCCESS, "已发起：$ruleId")
        }
        val executor = RuleExecutor(
            registry = registry,
            actions = mapOf(
                "action.toast" to Action { _, comp ->
                    observed += (comp.params["text"] as? JsonPrimitive)?.content.orEmpty()
                    ActionOutcome(StepStatus.SUCCESS, "ok")
                },
            ),
            cancellationCheckpoint = CancellationCheckpoint {},
            caller = caller,
        )
        val rule = Rule(
            id = "caller_rule",
            name = "主流程",
            type = RuleType.MANUAL,
            actions = listOf(
                RuleComponent(
                    type = "action.run_rule",
                    params = mapOf(
                        "rule" to JsonPrimitive("子流程A"),
                        "wait" to JsonPrimitive("true"),
                    ),
                    outputs = listOf(
                        OutputBinding("run_rule.result", "子结果"),
                        OutputBinding("run_rule.ok", "子成功"),
                    ),
                ),
                RuleComponent(
                    type = "action.toast",
                    params = mapOf("text" to JsonPrimitive("{子成功}|{子结果}")),
                ),
            ),
        )
        val log = runSuspend { executor.run(rule, "手动执行") }
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(listOf("true|子规则完成：子流程A"), observed)
    }
}
