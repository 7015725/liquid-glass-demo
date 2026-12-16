package com.flowglass.demo.system.exec

import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.OnError
import com.flowglass.engine.OutputCatalog
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.VariableDefinition
import com.flowglass.engine.VariableType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Real-entry regressions for the engine-flow lane (FG-ENG-02/09/12). Every case runs through
 * ExecutionEngine.run, i.e. the same path AppState.execute launches.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineFlowAuditTest {
    private fun item(
        id: Long,
        typeId: String,
        params: Map<String, String> = emptyMap(),
        onError: OnError = OnError.STOP,
        children: List<CommandItem> = emptyList(),
    ): CommandItem {
        val meta = requireNotNull(BuiltInComponents.registry().find(typeId)) { "missing $typeId" }
        val values = params.mapValues { (key, value) ->
            val spec = requireNotNull(meta.params.firstOrNull { it.key == key }) { "unknown $typeId.$key" }
            ParameterCodec.parse(spec, value)
        }
        return CommandItem(
            id = id,
            name = meta.name,
            parameter = ParameterCodec.formatComponent(meta, values),
            ic = Ic.Bolt,
            typeId = typeId,
            onError = onError,
            children = children,
            outputs = OutputCatalog.defaultBindings(meta),
        )
    }

    private fun command(vararg actions: CommandItem) = Cmd(
        id = 9001,
        auto = false,
        ic = Ic.Bolt,
        title = "engine-flow 审计",
        desc = "",
        actions = actions.toList(),
    )

    private fun setGlobalInt(name: String, value: String) = item(
        1,
        "action.set_var",
        mapOf(
            "name" to name, "value" to value, "type" to "int",
            "op" to "set", "scope" to "global", "retain" to "false",
        ),
    )

    private fun script(code: String) = item(
        2,
        "action.script",
        mapOf("script" to code, "timeout" to "10"),
    )

    @Test
    fun setVariablePublishesItsSummaryAsThePreviousResult() = runTest {
        val seen = mutableListOf<String>()
        val engine = ExecutionEngine(RuntimeEnvironment.getApplication()) { _, task ->
            if (task.typeId == "action.toast") seen += task.parameter
            TaskOutcome(StepStatus.SUCCESS, "完成")
        }

        val result = engine.run(
            command(
                item(
                    1,
                    "action.set_var",
                    mapOf(
                        "name" to "城市", "value" to "北京", "type" to "text",
                        "op" to "set", "scope" to "local", "retain" to "false",
                    ),
                ),
                item(2, "action.toast", mapOf("text" to "{上一步结果}", "duration" to "short")),
            ),
            "测试",
        )

        assertTrue(result.detail, result.ok)
        assertEquals(listOf("城市 = 北京"), seen)
    }

    @Test
    fun aLoopFailureWithoutOutputsDropsThePreviousIterationValues() = runTest {
        var httpCalls = 0
        val bodies = mutableListOf<String>()
        val engine = ExecutionEngine(RuntimeEnvironment.getApplication()) { _, task ->
            when (task.typeId) {
                "action.http_request" -> {
                    httpCalls++
                    when (httpCalls) {
                        1 -> TaskOutcome(
                            StepStatus.SUCCESS, "HTTP 200\n正文A",
                            mapOf("http.body" to "正文A", "http.status" to 200),
                        )
                        2 -> TaskOutcome(StepStatus.FAILURE, "HTTP 请求超时")
                        else -> TaskOutcome(
                            StepStatus.SUCCESS, "HTTP 204\n",
                            mapOf("http.body" to "", "http.status" to 204),
                        )
                    }
                }
                "action.toast" -> {
                    bodies += task.parameter
                    TaskOutcome(StepStatus.SUCCESS, "完成")
                }
                else -> TaskOutcome(StepStatus.SUCCESS, "完成")
            }
        }

        val result = engine.run(
            command(
                item(
                    1,
                    "block.loop",
                    mapOf("mode" to "times", "times" to "3"),
                    children = listOf(
                        item(
                            2,
                            "action.http_request",
                            mapOf(
                                "method" to "GET",
                                "url" to "https://example.com",
                                "headers" to "",
                                "body" to "",
                                "timeout" to "30",
                            ),
                            onError = OnError.CONTINUE,
                        ),
                        item(3, "action.toast", mapOf("text" to "{响应正文}", "duration" to "short")),
                    ),
                ),
            ),
            "测试",
        )

        // The HTTP failure is marked as a failed step (CONTINUE still fails the run), but the loop
        // must keep going and the next iteration must not see the previous body.
        assertEquals(listOf("正文A", "{响应正文}", ""), bodies)
    }

    @Test
    fun aScriptWriteObeysTheGlobalTypeCreatedEarlierInTheSameRun() = runTest {
        val globalWrites = linkedMapOf<String, Any?>()
        val globalDefinitions = mutableListOf<VariableDefinition>()
        val engine = ExecutionEngine(RuntimeEnvironment.getApplication())
        engine.variableWriter = { _, _, globals, _ -> globalWrites.putAll(globals) }
        engine.variableDefinitionWriter = { _, _, globals, _ -> globalDefinitions += globals }

        val result = engine.run(
            command(setGlobalInt("计数", "5"), script("set('global.计数', 'abc'); 'done';")),
            "测试",
        )

        assertEquals(StepStatus.FAILURE, result.steps[1].status)
        assertTrue(result.steps[1].detail, result.steps[1].detail.contains("不是整数"))
        assertEquals(5L, globalWrites["计数"])
        assertEquals(VariableType.INT, globalDefinitions.single { it.name == "计数" }.type)
        assertFalse(result.detail, result.ok)
    }

    @Test
    fun aScriptWriteObeysTheGlobalTypeChangedEarlierInTheSameRun() = runTest {
        val globalWrites = linkedMapOf<String, Any?>()
        val globalDefinitions = mutableListOf<VariableDefinition>()
        val engine = ExecutionEngine(RuntimeEnvironment.getApplication())
        engine.globalsProvider = {
            mapOf("计数" to JsonPrimitive("旧值")) to
                mapOf("计数" to GlobalVariableMeta(type = "text"))
        }
        engine.variableWriter = { _, _, globals, _ -> globalWrites.putAll(globals) }
        engine.variableDefinitionWriter = { _, _, globals, _ -> globalDefinitions += globals }

        val result = engine.run(
            command(setGlobalInt("计数", "5"), script("set('global.计数', 'abc'); 'done';")),
            "测试",
        )

        assertEquals(StepStatus.FAILURE, result.steps[1].status)
        assertTrue(result.steps[1].detail, result.steps[1].detail.contains("不是整数"))
        assertEquals(5L, globalWrites["计数"])
        assertEquals(VariableType.INT, globalDefinitions.single { it.name == "计数" }.type)
        assertFalse(result.detail, result.ok)
    }
}
