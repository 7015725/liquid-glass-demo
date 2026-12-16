package com.flowglass.engine

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

class EngineCoreTest {
    @Test
    fun registryRejectsDuplicateIdsAndListsByCategory() {
        val registry = ComponentRegistry()
        val normal = ComponentMeta("action.normal", "普通", "设备", ComponentKind.ACTION,
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)))
        val root = normal.copy(typeId = "action.root", name = "Root", minTier = Tier.ROOT)
        registry.register(normal)
        registry.register(root)

        assertEquals(listOf(normal, root), registry.byCategory("设备"))
        assertEquals(listOf(normal, root), registry.byKind(ComponentKind.ACTION))
        assertFailsWith<IllegalArgumentException> { registry.register(normal) }
    }

    @Test
    fun ruleJsonRoundTripsCurrentVersionAndRejectsUnsupportedVersions() {
        val rule = RuleFactory.create(RuleType.MANUAL, "测试规则").copy(
            enabled = true,
            runMode = RunMode.QUEUE,
            triggerMatch = MatchSpec(mode = MatchMode.CUSTOM, atLeast = 1, windowSeconds = 42),
            locals = listOf(LocalVariable("counter", "int", JsonPrimitive(3), resetEachRun = false)),
            actions = listOf(RuleComponent("action.delay", mapOf("duration" to JsonPrimitive(2000)), OnError.CONTINUE)),
        )
        val document = RuleDocument(
            rules = listOf(rule),
            ui = RuleUiMetadata(presentation = mapOf(rule.id to RulePresentation(legacyId = 101L))),
        )

        val encoded = RuleJson.encode(document)
        val decoded = RuleJson.decode(encoded)

        assertEquals(CURRENT_FORMAT_VERSION, decoded.formatVersion)
        assertEquals(OutputCatalog.normalizeDocument(document), decoded)
        assertTrue(encoded.contains("\"formatVersion\":$CURRENT_FORMAT_VERSION"))
        assertFailsWith<IllegalArgumentException> { RuleJson.decode("{\"formatVersion\":10,\"rules\":[]}") }
        assertFailsWith<IllegalArgumentException> { RuleJson.decode("{\"formatVersion\":1,\"rules\":[]}") }
    }

    @Test
    fun ruleFactoryCreatesUuidIdsAndManualRulesHaveNoTriggersOrConditions() {
        val first = RuleFactory.create(RuleType.MANUAL)
        val second = RuleFactory.create(RuleType.MANUAL)
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(first.id))
        assertNotEquals(first.id, second.id)
        assertTrue(first.triggers.isEmpty())
        assertTrue(first.conditions.isEmpty())
        assertFailsWith<IllegalArgumentException> { RuleJson.decode("""{"formatVersion":1,"rules":[{"id":"x","type":"other"}]}""") }
    }

    @Test
    fun builtInActionsExposeStableTypeIdsAndPermissionTiers() {
        val registry = ComponentRegistry()
        BuiltInActions.registerInto(registry)

        assertEquals(84, registry.byKind(ComponentKind.ACTION).size)
        assertEquals(84, registry.all().map { it.typeId }.distinct().size)
        assertEquals(Tier.ROOT, registry.find("action.root_shell")?.minTier)
        assertEquals(Tier.NORMAL, registry.find("action.airplane_mode")?.minTier)
        assertEquals(Tier.NORMAL, registry.find("action.mobile_data")?.minTier)
        assertEquals(Tier.NORMAL, registry.find("action.post_notification")?.minTier)
        assertTrue(registry.find("action.set_brightness")!!.permissions.contains("write_settings"))
        assertTrue(registry.find("action.screen_timeout")!!.permissions.contains("write_settings"))
        assertTrue(registry.find("action.global_action")!!.permissions.contains("a11y"))
        assertEquals(ParamType.TRI_STATE, registry.find("action.wifi_switch")!!.params.single().type)
        assertEquals(ParamType.APPLICATION, registry.find("action.launch_app")!!.params.single().type)
        assertEquals(ParamExpansion.SHELL_QUOTED, registry.find("action.root_shell")!!.params.single().expansion)
        val http = registry.find("action.http_request")!!
        assertEquals(listOf("method", "url", "headers", "body", "timeout"), http.params.map { it.key })
        assertEquals(ParamExpansion.URL_ENCODED, http.params.single { it.key == "url" }.expansion)
        assertEquals(ParamExpansion.PLAIN, http.params.single { it.key == "body" }.expansion)
        assertEquals(ParamExpansion.PLAIN, registry.find("action.post_notification")!!.params.first().expansion)
    }

    @Test
    fun builtInComponentsRegisterTriggersConditionsAndActionsTogether() {
        val registry = BuiltInComponents.registry()
        assertEquals(BuiltInComponents.all.size, registry.all().size)
        assertTrue(registry.byKind(ComponentKind.TRIGGER).any { it.outputs.isNotEmpty() })
        assertTrue(registry.byKind(ComponentKind.CONDITION).isNotEmpty())
        // 84 plain actions + 11 task-chain blocks/system actions.
        assertEquals(95, registry.byKind(ComponentKind.ACTION).size)
    }

    @Test
    fun validatorChecksManualShapeAndRequiredParameters() {
        val registry = ComponentRegistry()
        BuiltInActions.registerInto(registry)
        val rule = RuleFactory.create(RuleType.MANUAL, "通知").copy(
            actions = listOf(RuleComponent("action.post_notification", emptyMap())),
            triggers = listOf(RuleComponent("trigger.any")),
        )

        val issues = RuleValidator.validate(rule, registry)

        assertTrue(issues.any { it.path == "type" })
        assertTrue(issues.none { it.path == "actions[0].params.content" })
        val notification = registry.find("action.post_notification")!!
        val withOutputs = rule.copy(
            triggers = emptyList(),
            actions = listOf(RuleComponent("action.post_notification", emptyMap(), outputs = OutputCatalog.defaultBindings(notification))),
        )
        assertTrue(RuleValidator.validate(withOutputs, registry).isEmpty())
        assertTrue(RuleValidator.validate(rule.copy(
            triggers = emptyList(),
            actions = listOf(RuleComponent("action.unknown")),
        ), registry).any { it.path == "actions[0].type" })
    }

    @Test
    fun executorPreservesStopOnFailureBehavior() {
        val registry = ComponentRegistry()
        val firstMeta = ComponentMeta("action.first", "第一步", "测试", ComponentKind.ACTION,
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)))
        val secondMeta = ComponentMeta("action.second", "第二步", "测试", ComponentKind.ACTION,
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)))
        registry.register(firstMeta)
        registry.register(secondMeta)
        val first = Action { context, _ ->
            context.variables["value"] = "kept"
            ActionOutcome(StepStatus.FAILURE, "first failed")
        }
        val second = Action { context, _ ->
            ActionOutcome(if (context.variables["value"] == "kept") StepStatus.SUCCESS else StepStatus.FAILURE, "second ran")
        }
        val executor = RuleExecutor(
            registry,
            mapOf("action.first" to first, "action.second" to second),
            CancellationCheckpoint { /* This synchronous fixture has no cancellation source. */ },
        )

        val continueResult = runSuspend {
            executor.run(RuleFactory.create(RuleType.MANUAL, "continue").copy(actions = listOf(
                RuleComponent("action.first", onError = OnError.CONTINUE), RuleComponent("action.second"),
            )), "manual")
        }
        val stopResult = runSuspend {
            executor.run(RuleFactory.create(RuleType.MANUAL, "stop").copy(actions = listOf(
                RuleComponent("action.first"), RuleComponent("action.second"),
            )), "manual")
        }

        assertEquals(StepStatus.FAILURE, continueResult.status)
        // OnError.CONTINUE now actually continues; the old expectation documented the
        // placeholder behaviour where every failure skipped the rest of the task.
        assertEquals(StepStatus.SUCCESS, continueResult.steps[1].status)
        assertEquals(StepStatus.SKIPPED, stopResult.steps[1].status)
        assertFalse(stopResult.steps[1].detail.isBlank())
    }

    @Test
    fun unknownActionFailsTheRunInsteadOfLookingLikeASuccessfulSkip() = runSuspend {
        val executor = RuleExecutor(
            ComponentRegistry(),
            emptyMap(),
            CancellationCheckpoint { },
        )
        val log = executor.run(
            RuleFactory.create(RuleType.MANUAL, "未知动作").copy(
                actions = listOf(RuleComponent("action.not_registered")),
            ),
            "manual",
        )

        assertEquals(StepStatus.FAILURE, log.status)
        assertEquals(StepStatus.FAILURE, log.steps.single().status)
        assertTrue(log.steps.single().detail.contains("未注册"))
    }

    @Test
    fun ifConditionIsEvaluatedOnceWhenItFails() = runSuspend {
        var reads = 0
        val environment = object : ConditionEnvironment {
            override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
            override fun batteryPercent(): Int = 50
            override fun isCharging(): Boolean {
                reads++
                return false
            }
            override fun isScreenOn(): Boolean = true
        }
        val executor = RuleExecutor(
            BuiltInComponents.registry(),
            emptyMap(),
            CancellationCheckpoint { },
            environment = environment,
        )
        val rule = RuleFactory.create(RuleType.MANUAL, "条件单次求值").copy(
            actions = listOf(
                RuleComponent(
                    "block.if",
                    conditions = listOf(
                        RuleComponent("condition.charging", mapOf("state" to JsonPrimitive("charging"))),
                    ),
                ),
            ),
        )

        executor.run(rule, "manual")

        assertEquals(1, reads)
    }

    @Test
    fun unsupportedMatchModesAreRejectedByTheValidator() {
        val registry = BuiltInComponents.registry()
        val customTrigger = RuleFactory.create(RuleType.AUTO, "custom").copy(
            triggerMatch = MatchSpec(mode = MatchMode.CUSTOM, atLeast = 1),
        )
        val noneTrigger = RuleFactory.create(RuleType.AUTO, "none").copy(
            triggerMatch = MatchSpec(mode = MatchMode.NONE),
        )
        val customCondition = RuleFactory.create(RuleType.AUTO, "cond").copy(
            conditionMatch = MatchSpec(mode = MatchMode.CUSTOM, atLeast = 1),
        )

        assertTrue(RuleValidator.validate(customTrigger, registry).any { it.path == "triggerMatch" })
        assertTrue(RuleValidator.validate(noneTrigger, registry).any { it.path == "triggerMatch" })
        assertTrue(RuleValidator.validate(customCondition, registry).any { it.path == "conditionMatch" })
    }

    @Test
    fun importSupportCheckRejectsUnknownComponentsButKeepsLegacyPlaceholders() {
        val registry = BuiltInComponents.registry()
        val unknown = RuleFactory.create(RuleType.MANUAL, "未知").copy(
            actions = listOf(RuleComponent("action.not_registered")),
        )
        val legacy = RuleFactory.create(RuleType.MANUAL, "旧动作").copy(
            actions = listOf(RuleComponent("legacy.unknown")),
        )

        assertTrue(RuleValidator.validateSupport(RuleDocument(rules = listOf(unknown)), registry).isNotEmpty())
        assertTrue(RuleValidator.validateSupport(RuleDocument(rules = listOf(legacy)), registry).isEmpty())
    }

    @Test
    fun ruleExecutorInjectsTriggerContextVariablesIntoActionParameters() {
        val registry = ComponentRegistry()
        registry.register(ComponentMeta(
            "action.echo", "回显", "测试", ComponentKind.ACTION,
            params = listOf(ParamSpec("text", "文本", ParamType.TEXT, required = true)),
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)),
        ))
        var seen: String? = null
        val echo = Action { _, component ->
            seen = component.params["text"]?.toString()
            ActionOutcome(StepStatus.SUCCESS, "echoed")
        }
        val executor = RuleExecutor(
            registry,
            mapOf("action.echo" to echo),
            CancellationCheckpoint { /* This synchronous fixture has no cancellation source. */ },
        )
        val rule = RuleFactory.create(RuleType.MANUAL, "上下文").copy(
            actions = listOf(RuleComponent("action.echo", mapOf("text" to JsonPrimitive("{event.battery}")))),
        )

        runSuspend { executor.run(rule, "触发：电量", mapOf("event.battery" to 15)) }

        assertEquals("\"15\"", seen)
    }

    @Test
    fun manualRunLeavesRemovedEventVariableLiteral() {
        val registry = ComponentRegistry()
        registry.register(ComponentMeta(
            "action.echo", "回显", "测试", ComponentKind.ACTION,
            params = listOf(ParamSpec("text", "文本", ParamType.TEXT, required = true)),
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)),
        ))
        var seen: String? = null
        val echo = Action { _, component ->
            seen = component.params["text"]?.toString()
            ActionOutcome(StepStatus.SUCCESS, "echoed")
        }
        val environment = object : ConditionEnvironment {
            override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
            override fun batteryPercent(): Int = 42
            override fun isCharging(): Boolean = false
            override fun isScreenOn(): Boolean = true
        }
        val executor = RuleExecutor(
            registry,
            mapOf("action.echo" to echo),
            CancellationCheckpoint { },
            environment = environment,
        )
        val rule = RuleFactory.create(RuleType.MANUAL, "手动变量").copy(
            actions = listOf(RuleComponent("action.echo", mapOf("text" to JsonPrimitive("{电池电量}")))),
        )

        runSuspend { executor.run(rule, "手动执行") }

        assertEquals("\"{电池电量}\"", seen)
    }

    @Test
    fun batteryTriggerValueOverridesLiveBatteryDefault() {
        val registry = ComponentRegistry()
        registry.register(ComponentMeta(
            "action.echo", "回显", "测试", ComponentKind.ACTION,
            params = listOf(ParamSpec("text", "文本", ParamType.TEXT, required = true)),
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)),
        ))
        var seen: String? = null
        val echo = Action { _, component ->
            seen = component.params["text"]?.toString()
            ActionOutcome(StepStatus.SUCCESS, "echoed")
        }
        val environment = object : ConditionEnvironment {
            override fun zoneOffsetMinutes(atEpochMs: Long): Int = 0
            override fun batteryPercent(): Int = 42
            override fun isCharging(): Boolean = false
            override fun isScreenOn(): Boolean = true
        }
        val executor = RuleExecutor(
            registry,
            mapOf("action.echo" to echo),
            CancellationCheckpoint { },
            environment = environment,
        )
        val rule = RuleFactory.create(RuleType.AUTO, "电量触发").copy(
            actions = listOf(RuleComponent("action.echo", mapOf("text" to JsonPrimitive("{电池电量}")))),
        )

        runSuspend { executor.run(rule, "触发：电量", mapOf("电池电量" to 15)) }

        assertEquals("\"15\"", seen)
    }

    @Test
    fun ruleValidatorAcceptsUnicodeLocalVariableNamesMatchingVariableName() {
        val registry = BuiltInComponents.registry()
        val valid = RuleFactory.create(RuleType.MANUAL, "中文变量测试").copy(
            locals = listOf(LocalVariable(name = "电池温度", type = "text", initial = JsonPrimitive("36"))),
        )
        assertEquals(emptyList(), RuleValidator.validate(valid, registry))
        val invalid = RuleFactory.create(RuleType.MANUAL, "非法变量测试").copy(
            locals = listOf(LocalVariable(name = "bad{name}", type = "text", initial = JsonPrimitive("36"))),
        )
        assertTrue(RuleValidator.validate(invalid, registry).any { it.path.startsWith("locals") })
    }

    @Test
    fun cancelledActionRecordsCancelledTraceStatusInsteadOfFailure() {
        val registry = ComponentRegistry()
        registry.register(ComponentMeta(
            "action.cancel", "取消测试", "测试", ComponentKind.ACTION,
            supports = listOf(LayerSupport(ExecutionLayer.NORMAL)),
        ))
        val events = mutableListOf<com.flowglass.engine.log.TraceEvent>()
        val executor = RuleExecutor(
            registry,
            mapOf("action.cancel" to Action { _, _ -> throw kotlin.coroutines.cancellation.CancellationException("stopped") }),
            CancellationCheckpoint { },
            trace = com.flowglass.engine.log.TraceSink { events += it },
        )
        val rule = RuleFactory.create(RuleType.MANUAL, "取消规则").copy(
            actions = listOf(RuleComponent("action.cancel")),
        )

        var caught = false
        try {
            runSuspend { executor.run(rule, "手动执行") }
        } catch (_: kotlin.coroutines.cancellation.CancellationException) {
            caught = true
        }
        assertTrue(caught)
        assertTrue(events.any { it.componentTypeId == "action.cancel" && it.status == com.flowglass.engine.log.TraceStatus.CANCELLED })
        assertTrue(events.none { it.componentTypeId == "action.cancel" && it.status == com.flowglass.engine.log.TraceStatus.FAILURE })
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return checkNotNull(result) { "测试协程发生了非同步挂起" }.getOrThrow()
    }
}
