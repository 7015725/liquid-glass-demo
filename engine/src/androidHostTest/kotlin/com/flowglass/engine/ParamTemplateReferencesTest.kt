package com.flowglass.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 导出依赖扫描必须复用引擎的变量词法：作用域前缀要拆出来，转义字面量和未知前缀不是引用。
 */
class ParamTemplateReferencesTest {
    @Test
    fun unscopedAndScopedTokensAreReferences() {
        val refs = ParamTemplate.references("{城市} {global.城市} {rule.城市} {run.城市} {event.城市}")

        assertEquals(
            listOf(
                VariableReference(null, "城市"),
                VariableReference("global", "城市"),
                VariableReference("rule", "城市"),
                VariableReference("run", "城市"),
                VariableReference("event", "城市"),
            ),
            refs,
        )
    }

    @Test
    fun escapedLiteralsLegacySyntaxUnknownPrefixesAndShellExpansionAreSkipped() {
        val text = "{{城市}} {{global.城市}} %{城市} %{global.城市} {http.body} %{http.body} \${城市} echo hi"

        assertTrue(
            ParamTemplate.references(text).isEmpty(),
            "非变量片段不得进入依赖扫描：${ParamTemplate.references(text)}",
        )
    }

    @Test
    fun plainTextHasNoReferences() {
        assertTrue(ParamTemplate.references("echo hello").isEmpty())
    }
}
