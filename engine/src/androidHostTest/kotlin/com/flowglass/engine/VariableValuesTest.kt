package com.flowglass.engine

import kotlin.coroutines.startCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VariableValuesTest {
    private val scopedValues = mapOf<String, Any?>(
        "城市" to "上海",
        "global.城市" to "北京",
        "rule.城市" to "广州",
        "run.城市" to "深圳",
        "event.城市" to "杭州",
        "http.body" to "响应",
        "global.城市.区" to "朝阳",
    )

    @Test
    fun sixTypesUseChineseLabelsAndStableStorageKeys() {
        assertEquals(
            listOf("int", "boolean", "text", "int_list", "boolean_list", "text_list"),
            VariableType.values().map { it.storageKey },
        )
        assertEquals(VariableType.INT, VariableType.fromStorage("int"))
        assertEquals(VariableType.TEXT_LIST, VariableType.fromStorage("text_list"))
        assertEquals(null, VariableType.fromStorage("number"))
        assertEquals(null, VariableType.fromStorage("list"))
    }

    @Test
    fun integersRejectNonIntegersAndDivisionByZeroIsReported() {
        assertEquals(42L, VariableValues.parseInt("42"))
        assertTrue(assertFailsWith<IllegalArgumentException> { VariableValues.parseInt("4.2") }
            .message.orEmpty().contains("『4.2』不是整数"))

        val rule = Rule(
            id = "r", type = RuleType.MANUAL,
            locals = listOf(LocalVariable("计数", "int", JsonPrimitive(5))),
            actions = listOf(
                RuleComponent("action.set_var", params = mapOf(
                    "name" to JsonPrimitive("计数"),
                    "type" to JsonPrimitive("int"),
                    "op" to JsonPrimitive("add"),
                    "value" to JsonPrimitive("5"),
                    "scope" to JsonPrimitive("local"),
                    "retain" to JsonPrimitive("false"),
                )),
            ),
        )
        val log = runBlockingEngine(rule)
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals("计数 = 10", log.steps.single().detail)

        val divide = rule.copy(actions = listOf(
            rule.actions.single().copy(params = rule.actions.single().params +
                ("op" to JsonPrimitive("div")) +
                ("value" to JsonPrimitive("0"))),
        ))
        val divideLog = runBlockingEngine(divide)
        assertEquals(StepStatus.FAILURE, divideLog.status)
        assertTrue(divideLog.steps.single().detail.contains("不能除以 0"))
    }

    @Test
    fun booleansAcceptTheDocumentedWordsAndStoreBooleans() {
        for (word in listOf("true", "真", "1", "是")) assertEquals(true, VariableValues.parseBoolean(word))
        for (word in listOf("false", "假", "0", "否")) assertEquals(false, VariableValues.parseBoolean(word))
        assertFailsWith<IllegalArgumentException> { VariableValues.parseBoolean("2") }
        assertEquals("真", VariableValues.uiText(true))
        assertEquals("假", VariableValues.uiText(false))
    }

    @Test
    fun listsAcceptCommasNewlinesAndBracketsAndExpandAsCommaText() {
        assertEquals(listOf(1L, 2L, 3L), VariableValues.parse("1,2\n3", VariableType.INT_LIST))
        assertEquals(listOf(1L, 2L, 3L), VariableValues.parse("[1,2,3]", VariableType.INT_LIST))
        assertEquals(listOf("甲", "乙"), VariableValues.parse("甲,乙", VariableType.TEXT_LIST))
        assertEquals(listOf(true, false), VariableValues.parse("真,假", VariableType.BOOLEAN_LIST))
        assertFailsWith<IllegalArgumentException> {
            VariableValues.parse("1,不是整数", VariableType.INT_LIST)
        }
        assertEquals("1,2,3", VariableValues.text(listOf(1L, 2L, 3L)))
        assertEquals("x=甲,乙", ParamTemplate.expand("x={列表}", mapOf("列表" to listOf("甲", "乙"))))
    }

    @Test
    fun v3DocumentMigratesToV4WithDefaultNotes() {
        val v3 = """
            {"formatVersion":3,"rules":[
              {"id":"r","locals":[{"name":"count","type":"int","initial":1}]}
            ],"globals":{"greeting":"hello"}}
        """.trimIndent()
        val decoded = RuleJson.decodeWithMigration(v3)
        assertEquals(3, decoded.migratedFrom)
        assertEquals(CURRENT_FORMAT_VERSION, decoded.document.formatVersion)
        assertEquals("", decoded.document.rules.single().locals.single().note)
        assertEquals(GlobalVariableMeta(), decoded.document.globalMeta["greeting"])
    }

    @Test
    fun notesAndGlobalMetaRoundTrip() {
        val document = RuleDocument(
            rules = listOf(
                Rule(
                    id = "r",
                    locals = listOf(
                        LocalVariable(
                            name = "count",
                            type = "int",
                            initial = JsonPrimitive(1),
                            note = "累计次数",
                        ),
                    ),
                ),
            ),
            globals = mapOf("token" to JsonPrimitive("secret")),
            globalMeta = mapOf("token" to GlobalVariableMeta("text", "接口令牌")),
        )
        val decoded = RuleJson.decode(RuleJson.encode(document))
        assertEquals("累计次数", decoded.rules.single().locals.single().note)
        assertEquals(GlobalVariableMeta("text", "接口令牌"), decoded.globalMeta["token"])
    }

    @Test
    fun expandsChineseNamesAndKeepsEscapesJsonAndShellLiteral() {
        assertEquals("你好，世界", ParamTemplate.expand("你好，{名字}", mapOf("名字" to "世界")))
        assertEquals("{名字}", ParamTemplate.expand("{{名字}}", mapOf("名字" to "值")))
        assertEquals("前缀 {名字} 后缀", ParamTemplate.expand("前缀 {{名字}} 后缀", mapOf("名字" to "值")))
        assertEquals("你好 {不存在}", ParamTemplate.expand("你好 {不存在}", emptyMap()))
        assertEquals(
            """{"名字":"值","count":1}""",
            ParamTemplate.expand("""{"名字":"值","count":1}""", mapOf("名字" to "替换")),
        )
        assertEquals(
            "${'$'}{HOME} {名字}",
            ParamTemplate.expand("${'$'}{HOME} {名字}", emptyMap()),
        )
        val value = "a'; touch /tmp/pwn; echo '`whoami`"
        val expanded = ParamTemplate.expand("echo {名字}", mapOf("名字" to value), ParamExpansion.SHELL_QUOTED)
        assertTrue(expanded.startsWith("FG_V1="))
        val body = expanded.substringAfter('\n')
        assertTrue(body.contains("FG_V1"))
        assertFalse(body.contains("touch"))
    }

    @Test
    fun variableNameRulesAndBuiltInCatalog() {
        assertTrue(VariableName.isValid("上一步结果"))
        assertTrue(VariableName.isValid("foo_bar-1"))
        assertFalse(VariableName.isValid(""))
        assertFalse(VariableName.isValid("a b"))
        assertFalse(VariableName.isValid("a.b"))
        assertFalse(VariableName.isValid("1abc"))
        assertFalse(VariableName.isValid("a".repeat(VariableName.MAX_LENGTH + 1)))
        assertEquals(listOf("上一步结果"), BuiltInVariables.all.map { it.name })
        assertEquals(null, BuiltInVariables.byName["通知标题"])
    }

    @Test
    fun scopedVariableTokensResolveAndRejectUnknownPrefixes() {
        assertEquals("北京", ParamTemplate.expand("{global.城市}", scopedValues))
        assertEquals("广州", ParamTemplate.expand("{rule.城市}", scopedValues))
        assertEquals("深圳", ParamTemplate.expand("{run.城市}", scopedValues))
        assertEquals("杭州", ParamTemplate.expand("{event.城市}", scopedValues))
        assertEquals("上海", ParamTemplate.expand("{城市}", scopedValues))
        assertEquals("{http.body}", ParamTemplate.expand("{http.body}", scopedValues))
        assertEquals("{global.城市.区}", ParamTemplate.expand("{global.城市.区}", scopedValues))
        assertEquals("{global.城市}", ParamTemplate.expand("{{global.城市}}", scopedValues))
        assertEquals("%{global.城市}", ParamTemplate.expand("%{global.城市}", scopedValues))
        assertEquals(
            "FG_V1='北京'\nFG_V2='广州'\nprintf '%s' \"\${FG_V1}|\${FG_V2}\"",
            ParamTemplate.expand(
                "printf '%s' \"{global.城市}|{rule.城市}\"",
                scopedValues,
                ParamExpansion.SHELL_QUOTED,
            ),
        )
    }

    private fun runBlockingEngine(rule: Rule): RunLog {
        var result: RunLog? = null
        runSuspend {
            result = RuleExecutor(
                ComponentRegistry().apply { BuiltInComponents.all.forEach(::register) },
                emptyMap(),
                CancellationCheckpoint { },
            ).run(rule, "测试")
        }
        return requireNotNull(result)
    }

    private fun runSuspend(block: suspend () -> Unit) {
        var failure: Throwable? = null
        block.startCoroutine(
            kotlin.coroutines.Continuation(kotlin.coroutines.EmptyCoroutineContext) { outcome ->
                failure = outcome.exceptionOrNull()
            },
        )
        failure?.let { throw it }
    }
}
