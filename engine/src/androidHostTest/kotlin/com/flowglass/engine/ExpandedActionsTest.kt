package com.flowglass.engine

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExpandedActionsTest {
    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        return checkNotNull(outcome) { "测试协程发生了非同步挂起" }.getOrThrow()
    }

    private fun executor(
        extraActions: Map<String, Action> = emptyMap(),
        sink: VariableSink = VariableSink.Noop,
    ): RuleExecutor = RuleExecutor(
        registry = BuiltInComponents.registry(),
        actions = TextActions.handlers() + extraActions,
        cancellationCheckpoint = { },
        sink = sink,
    )

    @Test
    fun disabledActionIsSkippedWithoutBlockingFollowingSteps() {
        val executed = mutableListOf<String>()
        val rule = Rule(
            id = "r1",
            name = "停用动作跳过测试",
            actions = listOf(
                RuleComponent("action.toast", mapOf("text" to JsonPrimitive("一")), enabled = false),
                RuleComponent("action.toast", mapOf("text" to JsonPrimitive("二")), enabled = true),
            ),
        )
        val log = runSuspend {
            executor(
                extraActions = mapOf(
                    "action.toast" to Action { _, c ->
                        val text = (c.params["text"] as JsonPrimitive).content
                        executed += text
                        ActionOutcome(StepStatus.SUCCESS, "提示：$text")
                    },
                ),
            ).run(rule, "手动触发")
        }
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(listOf("二"), executed)
        assertEquals(StepStatus.SKIPPED, log.steps[0].status)
        assertEquals("动作已停用，已跳过", log.steps[0].detail)
        assertEquals(StepStatus.SUCCESS, log.steps[1].status)
    }

    @Test
    fun regexMatchAndReplacePublishOutputsAndSupportMultilineAndPipeInCodec() {
        val registry = BuiltInComponents.registry()
        val matchMeta = registry.find("action.regex_match")!!
        val matchParams = mapOf(
            "text" to JsonPrimitive("验证码: 482910\n有效"),
            "pattern" to JsonPrimitive("(验证码|动态码):\\s*(\\d{6})"),
            "ignoreCase" to JsonPrimitive("off"),
        )
        val encoded = ParameterCodec.formatComponent(matchMeta, matchParams)
        assertTrue(encoded.startsWith("{"))
        assertEquals(matchParams, ParameterCodec.parseComponent(matchMeta, encoded))

        val captured = mutableListOf<String>()
        val rule = Rule(
            id = "r_regex",
            name = "正则流水线",
            actions = listOf(
                RuleComponent("action.regex_match", matchParams),
                RuleComponent(
                    "action.regex_replace",
                    mapOf(
                        "text" to JsonPrimitive("{正则首个匹配}"),
                        "pattern" to JsonPrimitive("\\d+"),
                        "replacement" to JsonPrimitive("******"),
                        "scope" to JsonPrimitive("all"),
                        "ignoreCase" to JsonPrimitive("off"),
                    ),
                ),
                RuleComponent("action.toast", mapOf("text" to JsonPrimitive("{正则是否匹配}|{正则替换结果}"))),
            ),
        )
        val log = runSuspend {
            executor(
                extraActions = mapOf(
                    "action.toast" to Action { _, c ->
                        captured += (c.params["text"] as JsonPrimitive).content
                        ActionOutcome(StepStatus.SUCCESS, "ok")
                    },
                ),
            ).run(rule, "手动")
        }
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(listOf("true|验证码: ******"), captured)
    }

    @Test
    fun textProcessHandlesAllOperations() {
        fun runOp(text: String, op: String, arg: String = ""): String {
            val outcome = TextActions.textProcess(
                RuleComponent(
                    "action.text_process",
                    mapOf(
                        "text" to JsonPrimitive(text),
                        "operation" to JsonPrimitive(op),
                        "arg" to JsonPrimitive(arg),
                    ),
                ),
            )
            assertEquals(StepStatus.SUCCESS, outcome.status, outcome.detail)
            return outcome.outputs["text.result"].toString()
        }

        assertEquals("hello", runOp("  hello \n", "trim"))
        assertEquals("ABC", runOp("aBc", "upper"))
        assertEquals("abc", runOp("aBc", "lower"))
        assertEquals("b", runOp("a:b:c", "split_item", ":,1"))
        assertEquals("ell", runOp("hello", "substring", "1,4"))
        assertEquals("5", runOp("hello", "length"))
        assertEquals("a%20b%2F%E4%B8%AD", runOp("a b/中", "url_encode"))
        assertEquals("a b/中", runOp("a%20b%2F%E4%B8%AD", "url_decode"))
        assertEquals("Zmxvd2dsYXNz", runOp("flowglass", "b_encode"))
        assertEquals("flowglass", runOp("Zmxvd2dsYXNz", "b_decode"))
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            runOp("hello", "hash_sha"),
        )
    }

    @Test
    fun deleteVarRemovesLocalAndGlobalVariablesAndProtectsReadOnly() {
        var deletedRule = emptySet<String>()
        var deletedGlobal = emptySet<String>()
        val sink = object : VariableSink {
            override fun persist(rule: Map<String, Any?>, global: Map<String, Any?>) {}
            override fun persistDeletions(rule: Set<String>, global: Set<String>) {
                deletedRule = rule
                deletedGlobal = global
            }
        }
        val observed = mutableListOf<String>()
        val rule = Rule(
            id = "r_del",
            name = "删除变量测试",
            locals = listOf(LocalVariable("临时", "text", JsonPrimitive("abc"), resetEachRun = false)),
            actions = listOf(
                RuleComponent("action.delete_var", mapOf("name" to JsonPrimitive("临时"), "scope" to JsonPrimitive("local"))),
                RuleComponent("action.delete_var", mapOf("name" to JsonPrimitive("global.共享"), "scope" to JsonPrimitive("auto"))),
                RuleComponent("action.toast", mapOf("text" to JsonPrimitive("v=[{临时}][{global.共享}]"))),
            ),
        )
        val log = runSuspend {
            executor(
                extraActions = mapOf(
                    "action.toast" to Action { _, c ->
                        observed += (c.params["text"] as JsonPrimitive).content
                        ActionOutcome(StepStatus.SUCCESS, "ok")
                    },
                ),
                sink = sink,
            ).run(rule, "手动", globals = mapOf("共享" to "xyz"))
        }
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(setOf("临时"), deletedRule)
        assertEquals(setOf("共享"), deletedGlobal)
        // Missing variables stay unresolved literal placeholders in ParamTemplate.
        assertEquals(listOf("v=[{临时}][{global.共享}]"), observed)

        // Built-in variable cannot be deleted.
        val failRule = Rule(
            id = "r_del_ro",
            name = "只读保护",
            actions = listOf(
                RuleComponent("action.delete_var", mapOf("name" to JsonPrimitive("上一步结果"), "scope" to JsonPrimitive("auto"))),
            ),
        )
        val failLog = runSuspend { executor().run(failRule, "手动") }
        assertEquals(StepStatus.FAILURE, failLog.status)
    }

    @Test
    fun forEachIteratesDelimitedTextAndListVariableAndSupportsBreak() {
        val seen = mutableListOf<String>()
        val rule = Rule(
            id = "r_foreach",
            name = "遍历测试",
            locals = listOf(
                LocalVariable("清单", "text_list", RuleJson.format.parseToJsonElement("""["苹果","香蕉","橙子"]""")),
            ),
            actions = listOf(
                RuleComponent(
                    type = "block.foreach",
                    params = mapOf(
                        "source" to JsonPrimitive("{清单}"),
                        "separator" to JsonPrimitive("auto"),
                    ),
                    children = listOf(
                        RuleComponent("action.toast", mapOf("text" to JsonPrimitive("{当前序号}:{当前元素}"))),
                        RuleComponent(
                            type = "block.if",
                            conditions = listOf(
                                RuleComponent(
                                    "condition.variable",
                                    mapOf(
                                        "left" to JsonPrimitive("{当前元素}"),
                                        "op" to JsonPrimitive("eq"),
                                        "right" to JsonPrimitive("香蕉"),
                                    ),
                                ),
                            ),
                            children = listOf(RuleComponent("block.break")),
                        ),
                    ),
                ),
            ),
        )
        val log = runSuspend {
            executor(
                extraActions = mapOf(
                    "action.toast" to Action { _, c ->
                        seen += (c.params["text"] as JsonPrimitive).content
                        ActionOutcome(StepStatus.SUCCESS, "ok")
                    },
                ),
            ).run(rule, "手动")
        }
        assertEquals(StepStatus.SUCCESS, log.status)
        assertEquals(listOf("0:苹果", "1:香蕉"), seen)
    }

    @Test
    fun switchMatchesCaseAndFallbackDefaultAndNoopSucceeds() {
        val hit = mutableListOf<String>()
        fun switchRule(subject: String) = Rule(
            id = "r_switch",
            name = "分支测试",
            actions = listOf(
                RuleComponent("action.noop", mapOf("note" to JsonPrimitive("开始判断"))),
                RuleComponent(
                    type = "block.switch",
                    params = mapOf(
                        "subject" to JsonPrimitive(subject),
                        "matchMode" to JsonPrimitive("exact"),
                    ),
                    branches = listOf(
                        RuleBranch(caseValue = "wifi|ethernet", children = listOf(
                            RuleComponent("action.toast", mapOf("text" to JsonPrimitive("高速网络"))),
                        )),
                        RuleBranch(caseValue = "cellular", children = listOf(
                            RuleComponent("action.toast", mapOf("text" to JsonPrimitive("蜂窝网络"))),
                        )),
                        RuleBranch(caseValue = "", children = listOf(
                            RuleComponent("action.toast", mapOf("text" to JsonPrimitive("其他网络"))),
                        )),
                    ),
                ),
            ),
        )
        val handler = mapOf(
            "action.toast" to Action { _, c ->
                hit += (c.params["text"] as JsonPrimitive).content
                ActionOutcome(StepStatus.SUCCESS, "ok")
            },
        )
        runSuspend { executor(handler).run(switchRule("ethernet"), "手动") }
        runSuspend { executor(handler).run(switchRule("offline"), "手动") }
        assertEquals(listOf("高速网络", "其他网络"), hit)

        // Serialization round-trip preserves caseValue cleanly.
        val encoded = RuleJson.encode(RuleDocument(rules = listOf(switchRule("wifi"))))
        val decoded = RuleJson.decode(encoded)
        assertEquals("wifi|ethernet", decoded.rules.single().actions[1].branches[0].caseValue)
        val normalizedSwitch = OutputCatalog.normalizeRule(switchRule("wifi"), BuiltInComponents.registry())
        assertEquals(emptyList(), RuleValidator.validate(normalizedSwitch, BuiltInComponents.registry()))
    }
}
