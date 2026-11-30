package com.flowglass.demo.ui

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ParameterCodec
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallTitlePersistenceAuditTest {
    @get:Rule val tmp = TemporaryFolder()
    private val wait = "等它执行完再继续"
    private fun command(id: Long, title: String, actions: List<CommandItem> = emptyList()) =
        Cmd(id = id, auto = false, ic = Ic.Bolt, title = title, desc = "", actions = actions)
    private fun pair(target: String = "工作") = AppState().apply {
        oneTaps.addAll(listOf(command(1, target), command(2, "调用方", listOf(
            CommandItem(3, "执行另一条指令", "$target|$wait", Ic.Bolt, "action.run_rule"),
        )), command(4, "无关指令")))
    }

    @Test fun editorRenameKeepsReferencesAndUnrelatedEditsAfterReopen() {
        val state = pair()
        val file = File(tmp.root, "commands.json")
        val store = CommandStore(file)
        store.load()
        assertTrue(store.save(state.snapshot()))
        state.openEditor(1)
        state.setTitle(1, "工作|夜间")
        assertEquals("工作|夜间", state.find(1)?.title)
        assertTrue(state.rename(4, "另存的编辑"))
        assertTrue("整份合法数据必须仍能写入", store.save(state.snapshot()))
        val reopened = CommandStore(file).load().appState()
        assertEquals("另存的编辑", reopened.find(4)?.title)
        assertEquals("工作|夜间|$wait", reopened.find(2)?.actions?.single()?.parameter)
        assertTrue(reopened.validationIssues(reopened.find(2)!!).none { "找不到目标" in it })
        reopened.delete(1)
        assertNotNull("含分隔符的目标仍被调用，不能删除", reopened.find(1))
        assertTrue(reopened.rename(1, "新|工作|"))
        assertEquals("新|工作||$wait", reopened.find(2)?.actions?.single()?.parameter)
    }

    @Test fun exportAndCollidingImportPreserveWholeTargetAndMode() {
        val source = pair("工作|夜间")
        val local = AppState().apply { oneTaps.add(command(20, "工作|夜间")) }
        val incoming = parseImport(exportCommandJson(source, source.find(2)!!), local)
        assertEquals(setOf("调用方", "工作|夜间（导入）"), incoming.preview.commands.map { it.title }.toSet())
        local.applyCommandImport(incoming)
        val caller = local.oneTaps.single { it.title == "调用方" }
        assertEquals("工作|夜间（导入）|$wait", caller.actions.single().parameter)
        assertTrue(local.validationIssues(caller).none { "找不到目标" in it })
    }

    @Test fun editorRoundTripsWaitOptionsAndRejectsAnInvalidMode() {
        val meta = BuiltInComponents.registry().find("action.run_rule")!!
        for (mode in listOf(wait, "发起后立即继续")) {
            val fields = mapOf("rule" to "|夜|甲|", "wait" to mode)
            val display = ParameterForm.compose(meta, fields).getOrThrow()
            assertEquals(fields, ParameterForm.fields(meta, display))
            assertEquals("普通|$mode", ParameterForm.compose(meta, fields + ("rule" to "普通")).getOrThrow())
        }
        val rejected = runCatching { ParameterCodec.parseComponent(meta, "|夜|甲||无效模式") }.exceptionOrNull()
        assertTrue("非法等待模式仍须拒绝", rejected is IllegalArgumentException)
    }
}
