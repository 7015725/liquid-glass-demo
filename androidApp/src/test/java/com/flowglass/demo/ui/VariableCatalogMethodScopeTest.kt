package com.flowglass.demo.ui

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.VariableScope
import com.flowglass.engine.methodhook.AppMethodCall
import com.flowglass.engine.methodhook.MethodExtraction
import com.flowglass.engine.methodhook.MethodExtractionSource
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FG-EDIT-03: a method-call extraction is an output of the trigger that declares it. The editor
 * catalogue must scope it to the command being edited and to the variable picker position, and
 * must not hide it just because the command is disabled. The manager overview and reserved-name
 * validation stay app-wide and also cover disabled commands.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VariableCatalogMethodScopeTest {
    private val methodMeta = requireNotNull(BuiltInComponents.registry().find(AppMethodCall.TYPE_ID))

    private fun methodTrigger(id: Long, vararg names: String): CommandItem {
        val params = mapOf(
            "package" to JsonPrimitive("com.example.target"),
            "className" to JsonPrimitive("com.example.Target"),
            "methodName" to JsonPrimitive("submit"),
            "paramTypes" to JsonPrimitive("java.lang.String"),
            "extractions" to JsonPrimitive(
                AppMethodCall.encodeExtractions(
                    names.map { MethodExtraction(it, MethodExtractionSource.RESULT) },
                ),
            ),
        )
        return CommandItem(
            id = id,
            name = methodMeta.name,
            parameter = ParameterCodec.formatComponent(methodMeta, params),
            ic = Ic.Grid,
            typeId = AppMethodCall.TYPE_ID,
        )
    }

    private fun toast(id: Long, parameter: String = "") =
        CommandItem(id, "屏幕提示", parameter, Ic.Bolt, "action.toast")

    private fun command(
        id: Long,
        title: String,
        auto: Boolean = true,
        enabled: Boolean = true,
        triggers: List<CommandItem> = emptyList(),
        actions: List<CommandItem> = listOf(toast(id * 10)),
    ) = Cmd(
        id = id,
        auto = auto,
        ic = Ic.Bolt,
        title = title,
        desc = "",
        triggers = triggers,
        actions = actions,
        enabled = enabled,
    )

    private fun state(vararg commands: Cmd): AppState = AppState().also { state ->
        state.autoCmds.addAll(commands.filter { it.auto })
        state.oneTaps.addAll(commands.filterNot { it.auto })
    }

    private fun names(state: AppState, cmdId: Long, itemId: Long): List<String> =
        VariableCatalog.forEditor(
            state = state,
            cmdId = cmdId,
            context = VariablePickerContext(CommandSection.ACTIONS, itemId = itemId),
        ).map { it.name }

    @Test
    fun oneTapWithoutMethodTriggerCannotInsertAnotherCommandsExtraction() {
        val state = state(
            command(1, "甲", triggers = listOf(methodTrigger(11, "订单号"))),
            command(2, "乙", auto = false, actions = listOf(toast(20))),
        )

        val outputNames = VariableCatalog.forEditor(
            state = state,
            cmdId = 2,
            context = VariablePickerContext(CommandSection.ACTIONS, itemId = 20),
        ).filter { it.scope == VariableScope.OUTPUT }.map { it.name }

        assertTrue(
            "一键指令乙没有方法调用触发器，不得插入甲的输出；实际输出行：$outputNames",
            "订单号" !in outputNames,
        )
    }

    @Test
    fun disabledOwnerStillShowsItsOwnExtractionWhenEditingItsAction() {
        val state = state(
            command(
                1, "甲", enabled = false,
                triggers = listOf(methodTrigger(11, "订单号")),
                actions = listOf(toast(10)),
            ),
        )

        val outputNames = VariableCatalog.forEditor(
            state = state,
            cmdId = 1,
            context = VariablePickerContext(CommandSection.ACTIONS, itemId = 10),
        ).map { it.name }

        assertTrue(
            "停用指令甲编辑自己的动作时仍应看到稍后启用可用的提取字段；实际：$outputNames",
            "订单号" in outputNames,
        )
    }

    @Test
    fun eachCommandOnlySeesExtractionsFromItsOwnMethodTrigger() {
        val state = state(
            command(1, "甲", triggers = listOf(methodTrigger(11, "订单号"))),
            command(2, "乙", triggers = listOf(methodTrigger(21, "金额"))),
        )

        val outputNames = names(state, 2, 20)

        assertTrue("乙应看到自己的提取字段；实际：$outputNames", "金额" in outputNames)
        assertTrue("乙不得看到甲的订单号；实际：$outputNames", "订单号" !in outputNames)
    }

    @Test
    fun triggerSectionStillHidesTheTriggerOwnExtraction() {
        val state = state(command(1, "甲", triggers = listOf(methodTrigger(11, "订单号"))))

        val outputNames = VariableCatalog.forEditor(
            state = state,
            cmdId = 1,
            context = VariablePickerContext(CommandSection.TRIGGERS, itemId = 11),
        ).map { it.name }

        assertTrue("触发器参数不应插入触发器自身输出；实际：$outputNames", "订单号" !in outputNames)
    }

    @Test
    fun managerOverviewAndReservedNameCoverDisabledCommandExtraction() {
        val state = state(
            command(1, "甲", enabled = false, triggers = listOf(methodTrigger(11, "订单号"))),
        )

        val managerNames = VariableCatalog.forManager(state).map { it.name }
        assertTrue(
            "变量管理总览应列出停用指令仍保留的提取输出；实际：$managerNames",
            "订单号" in managerNames,
        )

        val invalid = VariableCatalog.validateName(state, "订单号", null, VariableScope.GLOBAL)
        assertTrue(
            "保留名校验不能因为指令停用就放行同名变量；实际：$invalid",
            invalid.orEmpty().contains("应用方法调用提供的输出变量"),
        )
    }
}
