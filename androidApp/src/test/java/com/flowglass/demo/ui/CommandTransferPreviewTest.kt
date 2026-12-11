package com.flowglass.demo.ui

import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.Rule
import com.flowglass.engine.RulePresentation
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FG-STO-02 / FG-STO-07：导出的全局声明必须按引擎变量词法解析作用域，
 * 覆盖恢复的预览必须展示实际写入的标题。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandTransferPreviewTest {
    private fun command(text: String, title: String = "导出指令", id: Long = 500L): Cmd = Cmd(
        id = id,
        auto = true,
        ic = Ic.Bolt,
        title = title,
        desc = "",
        actions = listOf(CommandItem(id + 1, "执行 Shell(Root)", text, Ic.Terminal, "action.root_shell")),
        enabled = true,
    )

    private fun stateWithGlobals(vararg names: String): AppState = AppState().also { state ->
        state.engineGlobals = names.associateWith { JsonPrimitive("value-$it") }
        state.engineGlobalMeta = names.associateWith { GlobalVariableMeta("text", "$it 备注") }
    }

    private fun exportedMeta(
        commandText: String,
        locals: List<LocalVariable> = emptyList(),
    ): Map<String, GlobalVariableMeta> {
        val state = stateWithGlobals("x", "y")
        val cmd = command(commandText)
        state.autoCmds.add(cmd)
        if (locals.isNotEmpty()) {
            val ruleId = "rule-${cmd.id}"
            state.engineRules = listOf(Rule(id = ruleId, name = cmd.title, locals = locals))
            state.engineUi = state.engineUi.copy(
                presentation = mapOf(ruleId to RulePresentation(legacyId = cmd.id)),
            )
        }
        return parseImport(exportCommandJson(state, cmd), state).document.globalMeta
    }

    @Test
    fun scopedGlobalReferenceExportsItsDeclarationAndNote() {
        val meta = exportedMeta("echo {global.x}")

        assertEquals(setOf("x"), meta.keys)
        assertEquals("x 备注", meta["x"]?.note)
    }

    @Test
    fun escapedLiteralNeverDeclaresTheSameNamedGlobal() {
        val meta = exportedMeta("echo {{x}} and {{global.y}}")

        assertTrue("转义字面量不是变量引用", meta.isEmpty())
    }

    @Test
    fun aBareReferenceShadowedByARuleLocalDoesNotExportTheGlobal() {
        val meta = exportedMeta(
            "echo {x}",
            locals = listOf(LocalVariable("x", "text", JsonPrimitive("local"))),
        )

        assertTrue("同名局部必须在导出时遮蔽全局", meta.isEmpty())
    }

    @Test
    fun aBareReferenceWithoutALocalStillExportsTheGlobal() {
        val meta = exportedMeta("echo {x}")

        assertEquals(setOf("x"), meta.keys)
    }

    @Test
    fun onlyRecognisedScopesReachGlobals() {
        val meta = exportedMeta("echo {http.body} %{global.x} {global.x}")

        assertEquals("只有识别的 {作用域.名字} 才引用变量", setOf("x"), meta.keys)
    }

    @Test
    fun backupPreviewShowsTheTitlesThatRestoreWrites() {
        val local = AppState().also { it.autoCmds.add(command("A", title = "A")) }
        val backup = AppState().also {
            it.autoCmds.add(command("B", title = "A"))
            it.oneTaps.add(
                command("C", title = "C", id = 600L).copy(
                    auto = false,
                    triggers = emptyList(),
                    conditions = emptyList(),
                ),
            )
        }

        val parsed = parseImport(exportBackupJson(backup, ThemeMode.SYSTEM), local)

        assertEquals(listOf("A", "C"), parsed.preview.commands.map { it.title })
        assertEquals(
            "预览标题必须与恢复后实际写入的标题一致",
            parsed.converted.autoCmds.map { it.title } + parsed.converted.oneTaps.map { it.title },
            parsed.preview.commands.map { it.title },
        )
    }
}
