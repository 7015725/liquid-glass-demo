package com.flowglass.demo.ui

import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.Rule
import com.flowglass.engine.RulePresentation
import com.flowglass.engine.RuleUiMetadata
import com.flowglass.engine.VariableScope
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FG-EDIT-07 / FG-EDIT-04：引用计数必须识别 `{global.名字}` / `{rule.名字}` 限定名，
 * 并按 VariableScopes.persisted 的遮蔽规则归属计数。变量管理页计的是“引用步骤数”，
 * 一个步骤里重复写同一变量只算一次。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VariableReferenceCountTest {
    private fun cmd(id: Long, title: String, parameter: String): Cmd = Cmd(
        id = id, auto = true, ic = Ic.Bolt, title = title, desc = "",
        actions = listOf(CommandItem(id * 10, "提示", parameter, Ic.Bell, "action.toast")),
        enabled = false,
    )

    private fun local(name: String) = LocalVariable(name = name, type = "text", initial = JsonPrimitive(""))

    private fun state(vararg cmds: Cmd, locals: Map<String, List<LocalVariable>> = emptyMap()): AppState {
        val s = AppState()
        s.autoCmds.addAll(cmds)
        s.engineGlobals = mapOf("城市" to JsonPrimitive("北京"))
        s.engineGlobalMeta = mapOf("城市" to GlobalVariableMeta(type = "text"))
        s.engineRules = cmds.map { Rule(id = "rule-${it.id}", name = it.title, locals = locals[it.title].orEmpty()) }
        s.engineUi = RuleUiMetadata(
            presentation = cmds.associate { "rule-${it.id}" to RulePresentation(legacyId = it.id) },
        )
        return s
    }

    @Test
    fun globalCountsQualifiedNamesButNotBareNamesShadowedByTheOwningRule() {
        val s = state(
            cmd(1, "甲", "{global.城市} 与 {城市}"),
            cmd(2, "乙", "{城市}"),
            cmd(3, "丙", "{global.城市}"),
            locals = mapOf("甲" to listOf(local("城市"))),
        )

        assertEquals(
            "显式 global 计入；甲的裸名被同名局部遮蔽，不应再算给全局",
            3,
            VariableCatalog.references(s, "城市", VariableScope.GLOBAL, null),
        )
    }

    @Test
    fun localCountsBareAndRuleQualifiedNamesOnlyInsideItsOwner() {
        val s = state(
            cmd(1, "甲", "{城市} + {rule.城市}"),
            cmd(2, "乙", "{城市}"),
            cmd(3, "丙", "{rule.城市}"),
            cmd(4, "丁", "{global.城市}"),
            locals = mapOf(
                "甲" to listOf(local("城市")),
                "乙" to listOf(local("城市")),
                "丙" to listOf(local("城市")),
                "丁" to listOf(local("城市")),
            ),
        )

        assertEquals(
            "同一步里裸名与 rule 限定名同时出现只算一次",
            1,
            VariableCatalog.references(s, "城市", VariableScope.LOCAL, 1),
        )
        assertEquals(
            "乙的裸名属于它自己的局部变量",
            1,
            VariableCatalog.references(s, "城市", VariableScope.LOCAL, 2),
        )
        assertEquals(
            "丙只有 {rule.城市}，也必须计入自己的局部变量",
            1,
            VariableCatalog.references(s, "城市", VariableScope.LOCAL, 3),
        )
        assertEquals(
            "其他指令里的 rule 限定名不能算给甲",
            0,
            VariableCatalog.references(s, "城市", VariableScope.LOCAL, 4),
        )
    }

    @Test
    fun editorPickerCountsALocalOnlyInsideItsCommand() {
        val s = state(
            cmd(1, "甲", "{城市}"),
            cmd(2, "乙", "{城市}"),
            locals = mapOf("甲" to listOf(local("城市")), "乙" to listOf(local("城市"))),
        )

        val row = VariableCatalog.forEditor(s, 1)
            .single { it.name == "城市" && it.scope == VariableScope.LOCAL }
        assertEquals("编辑器里的局部变量只统计本指令", 1, row.references)
    }

    @Test
    fun managerRowsReportTheSameScopedCounts() {
        val s = state(
            cmd(1, "甲", "{global.城市}"),
            cmd(2, "乙", "{rule.城市}"),
            locals = mapOf("甲" to listOf(local("城市")), "乙" to listOf(local("城市"))),
        )

        val rows = VariableCatalog.forManager(s)
        val global = rows.single { it.name == "城市" && it.scope == VariableScope.GLOBAL }
        assertEquals("变量管理页的全局行必须统计 {global.城市}", 1, global.references)

        val locals = rows.filter { it.name == "城市" && it.scope == VariableScope.LOCAL }
        assertEquals(2, locals.size)
        assertEquals("甲没有 rule 限定引用", 0, locals.single { it.ownerId == 1L }.references)
        assertEquals("乙的 {rule.城市} 必须计数", 1, locals.single { it.ownerId == 2L }.references)
    }
}
