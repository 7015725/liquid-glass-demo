package com.flowglass.demo.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Column
import com.flowglass.engine.VariableScope
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VariableEditingUiTest {
    @Test fun addCustomNamedGlobalAfterDeletionPreservesTheRemainingVariable() =
        addCustomVariable(VariableScope.GLOBAL, customName = "城市", customValue = "上海")

    @Test fun addCustomNamedLocalAfterDeletionPreservesTheRemainingVariable() =
        addCustomVariable(VariableScope.LOCAL, customName = "开关", customValue = "开启")

    @Test fun variablePanelShowsTheCurrentUserFacingSyntaxWithoutLegacyMention() {
        val state = AppState()
        val command = state.create(auto = false)
        ScreenHarness {
            Column { VariablePanel(state, command) }
        }.use { ui ->
            val copy = ui.texts().joinToString("\n")
            assertTrue("变量面板应说明当前指令作用域", copy.contains("{rule.名字}"))
            assertTrue("变量面板应说明全局作用域", copy.contains("{global.名字}"))
            assertFalse("不应再宣传运行期内部作用域", copy.contains("{run.变量名}"))
            assertFalse("不应再保留旧写法兼容提示", copy.contains("%{") || copy.contains("旧写法"))
        }
    }

    @Test fun variableRowAllowsInlineRenameAndUpdatesReferences() {
        assertInlineRename(UiStyle.GLASS)
    }

    @Test fun variableRowAllowsInlineRenameInMiuixStyle() {
        assertInlineRename(UiStyle.MIUIX)
    }

    @Test fun globalVariableShowsFullBracedNameAndCopiesOnTap() {
        val state = AppState()
        val command = state.create(auto = false)
        state.createVariable(VariableScope.GLOBAL, null, "城市", "text", "", "上海")

        ScreenHarness {
            Column { VariablePanel(state, command) }
        }.use { ui ->
            assertTrue("全局变量应展示完整 {global.名字}", ui.texts().contains("{global.城市}"))
            ui.click("复制变量{global.城市}")
            val clipboard = org.robolectric.RuntimeEnvironment.getApplication()
                .getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            assertEquals("{global.城市}", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
    }

    @Test fun addVariableRejectsDuplicateNameWithoutOverwritingExisting() {
        val state = AppState()
        val command = state.create(auto = false)
        state.createVariable(VariableScope.LOCAL, command.id, "开关", "int", "保留备注", "27")

        ScreenHarness {
            Column { VariablePanel(state, command) }
        }.use { ui ->
            ui.click("添加指令变量")
            ui.type("new-local-var-name", "开关")
            ui.type("new-local-var-value", "99")
            ui.click("确认添加指令变量")
            assertTrue("重名新增应留在表单内以便修改", ui.hasTag("new-local-var-name"))
            assertTrue("重名新增应显示错误提示", ui.hasTextContaining("名字已被占用"))
        }

        val kept = state.localsOf(command.id).single { it.name == "开关" }
        assertEquals(JsonPrimitive(27), kept.initial)
    }

    private fun assertInlineRename(style: UiStyle) {
        val before = AppStyle.current
        try {
            AppStyle.current = style
            val state = AppState()
            val command = state.create(auto = false)
            state.addItem(
                command.id, CommandSection.ACTIONS,
                CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" },
            )
            val toast = requireNotNull(state.find(command.id)).actions.single()
            state.setItemParameter(command.id, CommandSection.ACTIONS, toast.id, "当前：{旧名}")
            state.createVariable(VariableScope.LOCAL, command.id, "旧名", "text", "", "值")

            ScreenHarness {
                if (style == UiStyle.MIUIX) {
                    MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                        Column { VariablePanel(state, command) }
                    }
                } else {
                    Column { VariablePanel(state, command) }
                }
            }.use { ui ->
                assertTrue("应展示带花括号和作用域前缀的完整变量名", ui.texts().contains("{rule.旧名}"))
                ui.click("复制变量{rule.旧名}")
                val clipboard = org.robolectric.RuntimeEnvironment.getApplication()
                    .getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                assertEquals(
                    "点击变量名应复制含花括号的完整变量",
                    "{rule.旧名}",
                    clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
                )
                ui.click("修改变量名旧名")
                ui.type("variable-name-旧名", "新名")
                ui.click("保存变量名旧名")
            }

            assertEquals(listOf("新名"), state.localsOf(command.id).map { it.name })
            assertEquals("当前：{新名}", requireNotNull(state.find(command.id)).actions.single().parameter)
        } finally {
            AppStyle.current = before
            // Drain GlobalSnapshotManager's dispatch posted by mutating AppStyle.current so
            // Robolectric's between-test looper reset does not orphan AndroidUiDispatcher.
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun addCustomVariable(scope: VariableScope, customName: String, customValue: String) {
        val state = AppState()
        val command = state.create(auto = false)
        state.addItem(
            command.id, CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" },
        )
        val global = scope == VariableScope.GLOBAL
        val prefix = if (global) "g" else "var"
        val owner = if (global) null else command.id
        state.createVariable(scope, owner, "${prefix}1", "text", "", "")
        state.createVariable(scope, owner, "${prefix}2", "int", "保留备注", "27")

        ScreenHarness {
            Column { VariablePanel(state, command) }
        }.use { ui ->
            ui.click("删除变量${prefix}1")
            ui.click(if (global) "添加全局变量" else "添加指令变量")
            ui.type(if (global) "new-global-var-name" else "new-local-var-name", customName)
            ui.type(if (global) "new-global-var-value" else "new-local-var-value", customValue)
            ui.click(if (global) "确认添加全局变量" else "确认添加指令变量")
        }

        val retained = if (global) state.engineGlobals["${prefix}2"]
            else state.localsOf(command.id).single { it.name == "${prefix}2" }.initial
        assertEquals("新增不能覆盖原值", JsonPrimitive(27), retained)
        val saved = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        shadowOf(Looper.getMainLooper()).idle()
        val rows = VariableCatalog.forManager(saved).filter { it.scope == scope && it.ownerId == owner }
        val kept = rows.single { it.name == "${prefix}2" }
        assertEquals("新增不能覆盖原值", "27", kept.value)
        assertEquals("保留备注", kept.note)
        assertEquals(com.flowglass.engine.VariableType.INT, kept.type)
        val added = rows.single { it.name == customName }
        assertEquals(customValue, added.value)
    }

    @Test fun duplicateCreationDoesNotUpdateExistingLocalOrGlobal() {
        val state = AppState()
        val cmd = state.create(false)
        for (scope in listOf(VariableScope.LOCAL, VariableScope.GLOBAL)) {
            val owner = if (scope == VariableScope.LOCAL) cmd.id else null
            val name = if (owner != null) "本地数" else "全局数"
            state.createVariable(scope, owner, name, "int", "原备注", "27")
            state.createVariable(scope, owner, name, "text", "", "")
            val row = VariableCatalog.forManager(state).single { it.name == name }
            assertEquals("27", row.value)
            assertEquals("原备注", row.note)
            assertEquals(com.flowglass.engine.VariableType.INT, row.type)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
