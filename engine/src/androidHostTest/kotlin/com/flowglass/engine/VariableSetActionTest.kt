package com.flowglass.engine

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VariableSetActionTest {
    private fun rule(vararg actions: RuleComponent) = Rule(
        id = "rule-set",
        name = "变量",
        type = RuleType.MANUAL,
        enabled = true,
        actions = actions.toList(),
    )

    private class Sink : VariableSink {
        var ruleWrites: Map<String, Any?> = emptyMap()
        var globalWrites: Map<String, Any?> = emptyMap()
        var ruleDefinitions: List<VariableDefinition> = emptyList()
        var globalDefinitions: List<VariableDefinition> = emptyList()

        override fun persist(rule: Map<String, Any?>, global: Map<String, Any?>) {
            ruleWrites = rule
            globalWrites = global
        }

        override fun persistDefinitions(rule: List<VariableDefinition>, global: List<VariableDefinition>) {
            ruleDefinitions = rule
            globalDefinitions = global
        }
    }

    private fun executor(sink: Sink = Sink()) = RuleExecutor(
        ComponentRegistry().apply { BuiltInComponents.all.forEach(::register) },
        emptyMap(),
        CancellationCheckpoint { },
        sink = sink,
    )

    private fun set(
        name: String,
        value: String,
        type: String = "text",
        op: String = "set",
        scope: String = "local",
        retain: String = "false",
    ) = RuleComponent(
        "action.set_var",
        params = mapOf(
            "name" to JsonPrimitive(name),
            "value" to JsonPrimitive(value),
            "type" to JsonPrimitive(type),
            "op" to JsonPrimitive(op),
            "scope" to JsonPrimitive(scope),
            "retain" to JsonPrimitive(retain),
        ),
    )

    @Test
    fun newLocalIsCreatedEvenWhenTheRunValueIsNotRetained() = runSuspend {
        val sink = Sink()
        val log = executor(sink).run(rule(set("计数", "41", "int")), "测试")
        assertEquals(StepStatus.SUCCESS, log.status)
        assertTrue(sink.ruleWrites.isEmpty(), "retain=false must not write the run value")
        val definition = sink.ruleDefinitions.single()
        assertEquals("计数", definition.name)
        assertEquals(VariableScope.LOCAL, definition.scope)
        assertEquals(VariableType.INT, definition.type)
        assertTrue(definition.resetEachRun)
        assertEquals(41L, definition.initial)
    }

    @Test
    fun retainedLocalWritesBackAndStartsFromStoredValue() = runSuspend {
        val sink = Sink()
        val doc = rule(set("计数", "1", "int", "add", retain = "true")).copy(
            locals = listOf(LocalVariable("计数", "int", JsonPrimitive(5), resetEachRun = false)),
        )
        val log = executor(sink).run(doc, "测试")
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(mapOf("计数" to 6L), sink.ruleWrites)
    }

    @Test
    fun nonRetainedLocalStaysAtItsInitialValueForTheNextRun() = runSuspend {
        val sink = Sink()
        val doc = rule(set("计数", "1", "int", "add")).copy(
            locals = listOf(LocalVariable("计数", "int", JsonPrimitive(5), resetEachRun = true)),
        )
        val log = executor(sink).run(doc, "测试")
        assertEquals(StepStatus.SUCCESS, log.status)
        assertTrue(sink.ruleWrites.isEmpty(), "resetEachRun=true must not write the run value")
    }

    @Test
    fun newGlobalCarriesItsDefinitionAndValue() = runSuspend {
        val sink = Sink()
        val log = executor(sink).run(rule(set("总数", "9", "int", scope = "global")), "测试")
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(mapOf("总数" to 9L), sink.globalWrites)
        assertEquals(VariableScope.GLOBAL, sink.globalDefinitions.single().scope)
    }

    @Test
    fun invalidNumberFailsTheStepWithAReason() = runSuspend {
        val log = executor().run(rule(set("计数", "不是整数", "int")), "测试")
        assertEquals(StepStatus.FAILURE, log.status)
        assertTrue(log.steps.single().detail.contains("不是整数"))
    }

    @Test
    fun writingABuiltinIsRejected() = runSuspend {
        val log = executor().run(rule(set("上一步结果", "x")), "测试")
        assertEquals(StepStatus.FAILURE, log.status)
        assertTrue(log.steps.single().detail.contains("只读"))
    }

    @Test
    fun listAndBooleanValuesAreStoredAsTypedData() = runSuspend {
        val sink = Sink()
        val log = executor(sink).run(
            rule(
                set("列表", "1,2\n3", "int_list"),
                set("开关", "真", "boolean"),
            ),
            "测试",
        )
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(listOf(1L, 2L, 3L), sink.ruleDefinitions.first { it.name == "列表" }.initial)
        assertEquals(true, sink.ruleDefinitions.first { it.name == "开关" }.initial)
    }

    @Test
    fun integerDivisionTruncatesTowardZero() = runSuspend {
        val sink = Sink()
        val doc = rule(set("计数", "2", "int", "div", retain = "true")).copy(
            locals = listOf(LocalVariable("计数", "int", JsonPrimitive(5), resetEachRun = false)),
        )
        assertEquals(StepStatus.SUCCESS, executor(sink).run(doc, "测试").status)
        assertEquals(mapOf("计数" to 2L), sink.ruleWrites)
    }

    private fun runSuspend(block: suspend () -> Unit) {
        var failure: Throwable? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
            result.exceptionOrNull()?.let { failure = it }
        })
        failure?.let { throw it }
    }

    private val condEnv = object : ConditionEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = 480
        override fun batteryPercent(): Int? = 50
        override fun isCharging(): Boolean = false
        override fun isScreenOn(): Boolean = true
        override fun isDndOn(): Boolean? = false
        override fun networkType(): com.flowglass.engine.trigger.NetworkType =
            com.flowglass.engine.trigger.NetworkType.WIFI
        override fun fileExists(path: String, layer: ExecutionLayer?): Boolean? =
            path in setOf("/sdcard/Download", "/data/adb")
    }

    private fun condition(left: String, op: String, right: String = ""): RuleComponent =
        RuleComponent("condition.variable", params = mapOf(
            "left" to JsonPrimitive(left),
            "op" to JsonPrimitive(op),
            "right" to JsonPrimitive(right),
        ))

    @Test
    fun unsetAndEmptyAreDifferent() {
        val empty = mapOf("空" to "")
        assertTrue(Conditions.evaluate(condition("{空}", "set"), empty, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{空}", "empty"), empty, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{空}", "unset"), empty, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{不存在}", "unset"), empty, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{不存在}", "empty"), empty, condEnv, 0))
    }

    @Test
    fun numericTextAndEveryComparisonOperatorOutcomes() {
        val variables = mapOf("数" to 5L, "空" to "", "有" to "内容", "文本" to "你好", "真" to true, "假" to false)
        assertTrue(Conditions.evaluate(condition("{数}", "gt", "4"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{数}", "gt", "5"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{数}", "ge", "5"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{数}", "ge", "6"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{数}", "lt", "6"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{数}", "lt", "5"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{数}", "le", "5"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{数}", "le", "4"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{数}", "eq", "05"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{数}", "ne", "5"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{文本}", "eq", "你好"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{有}", "contains", "内"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{有}", "not_contains", "内"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{有}", "not_empty"), variables, condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("{空}", "not_empty"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{真}", "eq", "true"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{假}", "ne", "真"), variables, condEnv, 0))
        assertTrue(Conditions.evaluate(condition("/not/a/real/path", "file_not_exists"), emptyMap(), condEnv, 0))
    }

    @Test
    fun invalidIntegerComparisonsFailWithAReason() {
        val result = Conditions.evaluateDetailed(
            condition("{数}", "gt", "不是整数"),
            mapOf("数" to 5L),
            condEnv,
            0,
        )
        kotlin.test.assertFalse(result.passed)
        assertTrue(result.detail.contains("不是整数"))
    }

    @Test
    fun fileChecksAcceptVariablesAndDirectPaths() {
        assertTrue(Conditions.evaluate(condition("/sdcard/Download", "file_exists"), emptyMap(), condEnv, 0))
        kotlin.test.assertFalse(Conditions.evaluate(condition("/sdcard/Download", "file_not_exists"), emptyMap(), condEnv, 0))
        assertTrue(Conditions.evaluate(condition("{路径}", "file_exists"), mapOf("路径" to "/data/adb"), condEnv, 0))
        assertTrue(Conditions.evaluate(condition("/data/adb", "file_exists"), emptyMap(), condEnv, 0, ExecutionLayer.ROOT))
    }

    @Test
    fun pathsRejectControlCharactersAndQuoteShellWords() {
        kotlin.test.assertNull(ConditionPaths.validate("a\nb"))
        kotlin.test.assertNull(ConditionPaths.validate("a\u0000b"))
        kotlin.test.assertNull(ConditionPaths.validate(""))
        assertEquals("test -e '/sdcard/Download'", ConditionPaths.rootTestCommand("/sdcard/Download"))
        assertEquals(
            "test -e 'a'\\''; touch /tmp/x'",
            ConditionPaths.rootTestCommand("a'; touch /tmp/x"),
        )
        val injected = Conditions.evaluateDetailed(condition("a\nb", "file_exists"), emptyMap(), condEnv, 0)
        kotlin.test.assertFalse(injected.passed)
        assertTrue(injected.detail.contains("换行"))
    }
}
