package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EnvironmentVariablePickerTest {
    @Test
    fun editorAndManagerCataloguesExposeSystemEnvironmentUnderItsOwnScope() {
        val state = AppState()
        state.autoCmds.add(
            Cmd(
                id = 1,
                auto = false,
                ic = Ic.Bolt,
                title = "环境变量测试",
                desc = "",
                actions = listOf(CommandItem(1, "复制", "旧值", Ic.Copy, "action.copy_clipboard")),
            ),
        )

        val options = VariableCatalog.forEditor(state, 1)
        assertTrue(options.any { it.name == "上一步结果" && it.scope == VariableScope.BUILTIN })
        assertTrue(options.any { it.name == "当前时间" && it.scope == VariableScope.ENV })
        assertTrue(options.any { it.name == "电量" && it.scope == VariableScope.ENV })
        assertTrue(options.any { it.name == "剪贴板" && it.scope == VariableScope.ENV })
        assertEquals("{env.电量}", options.first { it.name == "电量" && it.scope == VariableScope.ENV }.templateReference())
        assertEquals("{上一步结果}", options.first { it.scope == VariableScope.BUILTIN }.templateReference())

        val managed = VariableCatalog.forManager(state)
        assertEquals(14, managed.count { it.scope == VariableScope.ENV })
        assertEquals("{env.剪贴板}", VariableCatalog.displayToken(VariableScope.ENV, "剪贴板"))
        assertEquals("{上一步结果}", VariableCatalog.displayToken(VariableScope.BUILTIN, "上一步结果"))
    }

    @Test
    fun pickerShowsSystemEnvironmentFirstAndInsertsPrefixedToken() {
        val before = AppStyle.current
        var value by mutableStateOf("")
        val options = listOf(
            VariableOption("电量", VariableScope.ENV, VariableType.INT, "当前电池电量（0–100）", "运行时读取", 0),
            VariableOption("上一步结果", VariableScope.BUILTIN, VariableType.TEXT, "上一步执行的结果摘要", "运行时提供", 0),
            VariableOption("通知标题", VariableScope.OUTPUT, VariableType.TEXT, "通知内容", "运行时提供", 0, ownerTitle = "通知指令"),
        )
        try {
            EditorFollowupUiHarness {
                VariableTextField(
                    value = value,
                    tag = "param-value",
                    variables = options,
                    multiline = false,
                    onValue = { value = it },
                )
            }.use { ui ->
                ui.click("插入变量")
                ui.await("变量标签页应显示系统环境并选中首组") {
                    val texts = ui.texts(dialog = true)
                    "系统环境" in texts && "内置变量" in texts && "输出变量" in texts &&
                        "{env.电量}" in texts
                }
                val texts = ui.texts(dialog = true)
                assertTrue("系统环境标签应排在最前", texts.indexOf("系统环境") < texts.indexOf("内置变量"))
                assertTrue("内置变量标签应在输出变量之前", texts.indexOf("内置变量") < texts.indexOf("输出变量"))
                assertTrue("空分类标签应隐藏", "局部变量" !in texts && "全局变量" !in texts)
                assertTrue("当前分类之外的变量不应混在列表中", "{上一步结果}" !in texts && "{通知标题}" !in texts)

                ui.click("输出变量", dialog = true)
                ui.await("切换到输出变量后只显示输出变量") {
                    val switched = ui.texts(dialog = true)
                    "{通知标题}" in switched && "{env.电量}" !in switched && "{上一步结果}" !in switched
                }

                ui.click("系统环境", dialog = true)
                ui.await("切回系统环境后恢复环境变量") {
                    val switched = ui.texts(dialog = true)
                    "{env.电量}" in switched && "{通知标题}" !in switched
                }
                ui.click("{env.电量}", dialog = true)
                ui.await("选择电量后应插入带作用域前缀的 token") { value == "{env.电量}" }
                assertEquals("{env.电量}", value)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
