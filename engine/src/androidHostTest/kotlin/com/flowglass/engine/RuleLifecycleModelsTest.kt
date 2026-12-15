package com.flowglass.engine

import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemComponentEntry
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.TriggerTypes
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RuleLifecycleModelsTest {
    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(outcome: Result<T>) {
                result = outcome
            }
        })
        return result!!.getOrThrow()
    }

    @Test
    fun v7DocumentMigratesCleanlyToV8WithDefaults() {
        val v7Json = """
            {
              "formatVersion": 7,
              "rules": [
                {
                  "id": "r-v7",
                  "name": "旧规则",
                  "type": "auto",
                  "enabled": true,
                  "triggers": [{"type": "trigger.screen_on"}],
                  "actions": [{"type": "action.toast", "params": {"message": "hi"}}]
                }
              ],
              "ui": {"running": true, "mode": 1}
            }
        """.trimIndent()
        val decoded = RuleJson.decodeWithMigration(v7Json)
        assertEquals(7, decoded.migratedFrom)
        assertEquals(CURRENT_FORMAT_VERSION, decoded.document.formatVersion)
        val rule = decoded.document.rules.single()
        assertEquals(ActionExecutionMode.SERIAL, rule.actionMode)
        assertEquals(RuleConcurrency.ASYNC, rule.ruleConcurrency)
        assertEquals(null, rule.quit)
        assertEquals(null, rule.hooks)
    }

    @Test
    fun quitAndHooksRoundTripAndManualHookValidationWorks() {
        val autoRule = Rule(
            id = "r-auto",
            name = "自动规则",
            type = RuleType.AUTO,
            enabled = true,
            actionMode = ActionExecutionMode.PARALLEL,
            ruleConcurrency = RuleConcurrency.SYNC,
            triggers = listOf(RuleComponent("trigger.screen_on")),
            actions = listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("ok")))),
            quit = QuitSpec(
                enabled = true,
                policy = QuitPolicy.ONCE,
                triggers = listOf(RuleComponent("trigger.screen_off")),
                conditionMatch = MatchSpec(mode = MatchMode.ANY),
                conditions = listOf(RuleComponent("condition.charging", mapOf("state" to JsonPrimitive("charging")))),
                actions = listOf(RuleComponent("action.vibrate", mapOf("duration" to JsonPrimitive(200)))),
                actionMode = ActionExecutionMode.PARALLEL,
            ),
            hooks = RuleHooks(
                onEnabled = HookActionGroup(
                    actions = listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("enabled")))),
                    actionMode = ActionExecutionMode.SERIAL,
                ),
                onStopped = HookActionGroup(
                    actions = listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("stopped")))),
                    actionMode = ActionExecutionMode.PARALLEL,
                ),
            ),
        )
        val doc = RuleDocument(rules = listOf(autoRule))
        val encoded = RuleJson.encode(doc)
        val decoded = RuleJson.decode(encoded)
        val restored = decoded.rules.single()
        assertEquals(autoRule.actionMode, restored.actionMode)
        assertEquals(autoRule.ruleConcurrency, restored.ruleConcurrency)
        assertEquals(autoRule.quit, restored.quit)
        assertEquals(autoRule.hooks, restored.hooks)
        val autoIssues = RuleValidator.validate(restored, BuiltInComponents.registry())
        assertTrue(autoIssues.isEmpty(), "Expected no issues but got: $autoIssues")

        // Manual rule with auto-only hooks must fail validation.
        val badManual = Rule(
            id = "r-manual-bad",
            name = "一键坏规则",
            type = RuleType.MANUAL,
            actions = listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("go")))),
            hooks = RuleHooks(
                onEnabled = HookActionGroup(
                    actions = listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("nope")))),
                ),
            ),
        )
        val issues = RuleValidator.validate(badManual, BuiltInComponents.registry())
        assertTrue(issues.any { it.path == "hooks" })

        // Manual rule with onStart + onStopped + quit is valid.
        val goodManual = badManual.copy(
            id = "r-manual-ok",
            hooks = RuleHooks(
                onStart = HookActionGroup(listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("start"))))),
                onStopped = HookActionGroup(listOf(RuleComponent("action.toast", mapOf("message" to JsonPrimitive("stop"))))),
            ),
            quit = QuitSpec(
                enabled = true,
                policy = QuitPolicy.ONLY_WHEN_RUNNING,
                triggers = listOf(RuleComponent("trigger.screen_off")),
            ),
        )
        val goodManualNorm = OutputCatalog.normalizeRule(goodManual, BuiltInComponents.registry())
        assertTrue(RuleValidator.validate(goodManualNorm, BuiltInComponents.registry()).isEmpty())
    }

    @Test
    fun systemActionWhitelistFallsBackToAppWhenRequiresAppSideIsTrue() {
        val entry = SystemRuleEntry(
            id = "sys-1",
            cmdId = 1L,
            name = "按键规则",
            enabled = true,
            triggers = listOf(SystemComponentEntry(TriggerTypes.KEY_EVENT, "按键")),
            actions = listOf(SystemComponentEntry("action.vibrate", "振动")),
            requiresAppSide = false,
        )
        assertTrue(SystemActionWhitelist.canRunOnSystem(entry))
        assertFalse(SystemActionWhitelist.canRunOnSystem(entry.copy(requiresAppSide = true)))
    }

    @Test
    fun parallelActionExecutionRunsAllStepsThroughParallelRunnerAndPreservesStepOrder() {
        val registry = BuiltInComponents.registry()
        var runnerInvoked = false
        val executed = mutableListOf<String>()
        val rule = Rule(
            id = "r-par",
            name = "并行动作",
            type = RuleType.MANUAL,
            actionMode = ActionExecutionMode.PARALLEL,
            actions = listOf(
                RuleComponent("action.toast", mapOf("message" to JsonPrimitive("A"))),
                RuleComponent("action.toast", mapOf("message" to JsonPrimitive("B"))),
                RuleComponent("action.toast", mapOf("message" to JsonPrimitive("C"))),
            ),
        )
        val executor = RuleExecutor(
            registry = registry,
            actions = mapOf(
                "action.toast" to Action { _, component ->
                    val msg = (component.params["message"] as? JsonPrimitive)?.content.orEmpty()
                    executed += msg
                    ActionOutcome(StepStatus.SUCCESS, "msg=$msg")
                },
            ),
            cancellationCheckpoint = CancellationCheckpoint { },
            parallelRunner = { tasks ->
                runnerInvoked = true
                // Execute in reverse order to prove step aggregation still preserves declaration order.
                tasks.reversed().forEach { it() }
            },
        )
        val log = runSuspend { executor.run(rule, "手动执行") }
        assertTrue(runnerInvoked)
        assertEquals(listOf("C", "B", "A"), executed)
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(listOf("msg=A", "msg=B", "msg=C"), log.steps.map { it.detail })
        assertNotNull(log.id)
    }
}
