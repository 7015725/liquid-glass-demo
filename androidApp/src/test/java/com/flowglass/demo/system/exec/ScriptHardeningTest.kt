package com.flowglass.demo.system.exec

import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.exportCommandJson
import com.flowglass.demo.ui.parseImport
import com.flowglass.engine.ScriptVariableAccess
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScriptHardeningTest {
    private fun scriptItem(script: String, timeout: Int = 3) = CommandItem(
        id = 1,
        name = "执行脚本",
        parameter = buildJsonObject {
            put("script", JsonPrimitive(script))
            put("timeout", JsonPrimitive(timeout))
        }.toString(),
        ic = Ic.Bolt,
        typeId = "action.script",
    )

    private fun scriptCmd(item: CommandItem) = Cmd(
        id = 1,
        auto = false,
        ic = Ic.Bolt,
        title = "脚本安全测试",
        desc = "",
        actions = listOf(item),
    )

    private fun variables(): ScriptVariableAccess {
        val map = linkedMapOf<String, Any?>()
        return object : ScriptVariableAccess {
            override fun read(name: String): Any? = map[name]
            override fun write(name: String, value: Any?) { map[name] = value }
            override fun names(): Set<String> = map.keys
        }
    }

    @Test
    fun booleanExpressionBlocksJavaReflectionAndContextAccess() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(ScriptTask.evaluateBooleanExpression(context, "1 + 1 === 2", 3, emptyMap()).passed)
        assertFalse(
            ScriptTask.evaluateBooleanExpression(
                context,
                "typeof java !== 'undefined' && java.lang.Runtime.getRuntime() != null",
                3,
                emptyMap(),
            ).passed,
        )
        assertFalse(
            ScriptTask.evaluateBooleanExpression(
                context,
                "typeof context !== 'undefined' && context != null",
                3,
                emptyMap(),
            ).passed,
        )
    }

    @Test
    fun sparseAndCyclicJsArraysFailSafelyWithoutOomOrStackOverflow() {
        val context = RuntimeEnvironment.getApplication()
        val sparseItem = scriptItem("var a = []; a[1000000] = 1; set('x', a);")
        val sparse = ScriptTask.run(context, scriptCmd(sparseItem), sparseItem, variables())
        assertEquals(StepStatus.FAILURE, sparse.status)

        val cyclicItem = scriptItem("var a = []; a.push(a); set('x', a);")
        val cyclic = ScriptTask.run(context, scriptCmd(cyclicItem), cyclicItem, variables())
        assertEquals(StepStatus.FAILURE, cyclic.status)
    }

    @Test
    fun commandTransferFlagsJsExpressionConditionAndSensitiveActions() {
        val state = AppState()
        val cmd = Cmd(
            id = 50L,
            auto = true,
            ic = Ic.Bolt,
            title = "敏感规则",
            desc = "",
            triggers = listOf(CommandItem(51L, "WiFi", "connected|", Ic.Wifi, "trigger.wifi")),
            conditions = listOf(CommandItem(52L, "脚本条件", """{"script":"true","timeout":3}""", Ic.Bolt, "condition.js_expression")),
            actions = listOf(
                CommandItem(53L, "发送短信", """{"mode":"draft","recipient":"10086","body":"hi"}""", Ic.Message, "action.send_sms"),
            ),
            enabled = true,
        )
        val json = exportCommandJson(state, cmd)
        val parsed = parseImport(json, state)
        val sensitive = parsed.preview.commands.single().sensitive
        assertTrue("expected condition.js_expression in $sensitive", sensitive.any { "JavaScript" in it || "脚本" in it })
        assertTrue("expected action.send_sms in $sensitive", sensitive.any { "短信" in it })
    }
}
