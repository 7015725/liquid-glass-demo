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
                ui.await("变量分组应使用系统环境与内置变量") {
                    val texts = ui.texts(dialog = true)
                    "系统环境" in texts && "内置变量" in texts &&
                        "{env.电量}" in texts && "{上一步结果}" in texts
                }
                val texts = ui.texts(dialog = true)
                assertTrue("系统环境分组应排在内置变量之前", texts.indexOf("系统环境") < texts.indexOf("内置变量"))
                ui.click("{env.电量}", dialog = true)
                ui.await("选择电量后应插入带作用域前缀的 token") { value == "{env.电量}" }
                assertEquals("{env.电量}", value)
            }
        } finally {
            AppStyle.current = before
        }
    }
}
