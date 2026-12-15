package com.flowglass.demo.system.floatingtool

import android.app.Application
import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.CommandCatalog
import com.flowglass.demo.ui.CommandSection
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolCodec
import com.flowglass.engine.FloatingToolSpec
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.RuleComponent
import com.flowglass.engine.VariableScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FloatingToolContextExecutionTest {

    @Test
    fun runAdHocActionsUsesCapturedVariablesAndLiveGlobalsAndPersistsGlobalWrites() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val observed = mutableListOf<String>()
        val globals = linkedMapOf<String, JsonElement>("计数" to JsonPrimitive(5))
        val globalMeta = linkedMapOf("计数" to GlobalVariableMeta(type = "int"))

        val engine = ExecutionEngine(ctx) { _, task ->
            observed += task.parameter
            TaskOutcome(StepStatus.SUCCESS, "ok")
        }.apply {
            globalsProvider = { globals to globalMeta }
            variableWriter = { _, _, globalWrites, _ ->
                globalWrites.forEach { (k, v) ->
                    if (v is Number) globals[k] = JsonPrimitive(v.toLong())
                }
            }
        }

        val captured = mapOf<String, Any?>(
            "通知内容" to "验证码 8842",
            "rule.前缀" to "OTP",
            "前缀" to "OTP",
        )
        val actions = listOf(
            RuleComponent(
                type = "action.set_var",
                params = mapOf(
                    "name" to JsonPrimitive("计数"),
                    "type" to JsonPrimitive("int"),
                    "value" to JsonPrimitive("1"),
                    "op" to JsonPrimitive("add"),
                    "scope" to JsonPrimitive("global"),
                    "retain" to JsonPrimitive("false"),
                ),
            ),
            RuleComponent(
                type = "action.copy_clipboard",
                params = mapOf(
                    "text" to JsonPrimitive("{前缀}-{通知内容}-{global.计数}"),
                ),
            ),
        )

        val result = engine.runAdHocActions(
            title = "悬浮按钮：复制",
            sourceCmdId = 42L,
            actions = actions,
            reason = "悬浮工具(otp)：单击",
            capturedVariables = captured,
        )

        assertTrue("Expected ad-hoc actions to succeed: ${result.detail}", result.ok)
        assertEquals(listOf("OTP-验证码 8842-6"), observed)
        assertEquals(JsonPrimitive(6L), globals["计数"])
    }

    @Test
    fun variableRenameUpdatesFloatingToolButtonLabelsAndNestedActions() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.setLocal(cmd.id, "前缀", "OTP", "text")
        val spec = FloatingToolSpec(
            buttons = listOf(
                FloatingToolButton(
                    id = "b1",
                    label = "复制 {rule.前缀}",
                    tapActions = listOf(
                        RuleComponent(
                            type = "action.copy_clipboard",
                            params = mapOf("text" to JsonPrimitive("内容：{前缀}")),
                        ),
                    ),
                    longPressActions = listOf(
                        RuleComponent(
                            type = "action.toast",
                            params = mapOf("text" to JsonPrimitive("长按：{rule.前缀}")),
                        ),
                    ),
                ),
            ),
        )
        val meta = requireNotNull(BuiltInComponents.registry().find(FloatingToolCodec.SHOW_TYPE_ID))
        val encodedParam = ParameterCodec.formatComponent(
            meta,
            mapOf(
                "tag" to JsonPrimitive("bar_{前缀}"),
                "config" to JsonPrimitive(FloatingToolCodec.encode(spec)),
            ),
        )
        val option = CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == FloatingToolCodec.SHOW_TYPE_ID }
            .copy(defaultParameter = encodedParam)
        state.addItem(cmd.id, CommandSection.ACTIONS, option)

        assertTrue(state.renameVariable(cmd.id, "前缀", "标签前缀", VariableScope.LOCAL))

        val updatedParam = requireNotNull(state.find(cmd.id)).actions.single().parameter
        val (tag, rawConfig) = FloatingToolManager.parseShowParams(updatedParam)
        val decoded = FloatingToolCodec.decode(rawConfig)
        assertEquals("bar_{标签前缀}", tag)
        assertEquals("复制 {rule.标签前缀}", decoded.buttons.single().label)
        assertEquals(
            JsonPrimitive("内容：{标签前缀}"),
            decoded.buttons.single().tapActions.single().params["text"],
        )
        assertEquals(
            JsonPrimitive("长按：{rule.标签前缀}"),
            decoded.buttons.single().longPressActions.single().params["text"],
        )
    }
}
