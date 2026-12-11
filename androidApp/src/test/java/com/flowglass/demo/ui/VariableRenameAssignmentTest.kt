package com.flowglass.demo.ui

import android.os.Looper
import com.flowglass.demo.system.exec.JavaCodeGate
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.Rule
import com.flowglass.engine.RulePresentation
import com.flowglass.engine.RuleUiMetadata
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * FG-STO-10: renaming a variable must follow semantic write targets (action.set_var.name) as
 * well as real read tokens, while leaving escaped literals ({{x}}), shell/JS interpolation
 * (${x}) and unrelated scopes untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VariableRenameAssignmentTest {
    private fun item(id: Long, typeId: String, parameter: String) = CommandItem(
        id = id,
        name = if (typeId == "action.set_var") "设置变量" else "屏幕提示",
        parameter = parameter,
        ic = Ic.Bolt,
        typeId = typeId,
    )

    private fun cmd(id: Long, title: String, vararg actions: CommandItem) = Cmd(
        id = id, auto = true, ic = Ic.Bolt, title = title, desc = "",
        actions = actions.toList(), enabled = false,
    )

    private fun local(name: String) = LocalVariable(name = name, type = "text", initial = JsonPrimitive(""))

    private fun state(
        vararg cmds: Cmd,
        locals: Map<Long, List<LocalVariable>> = emptyMap(),
    ): AppState {
        val s = AppState()
        s.autoCmds.addAll(cmds)
        s.engineRules = cmds.map { Rule(id = "rule-${it.id}", name = it.title, locals = locals[it.id].orEmpty()) }
        s.engineUi = RuleUiMetadata(
            presentation = cmds.associate { "rule-${it.id}" to RulePresentation(legacyId = it.id) },
        )
        return s
    }

    @Test
    fun globalRenameRewritesTheAssignmentTargetButKeepsLiteralsAndNativeSyntax() {
        val toast = item(
            11, "action.toast",
            "显示 {城市} / {{城市}} / \${城市} / %{城市} / {global.城市}",
        )
        val set = item(12, "action.set_var", "城市|text|上海|set|global|false")
        val s = state(cmd(1, "甲", toast, set))
        s.engineGlobals = mapOf("城市" to JsonPrimitive("北京"))

        s.renameVariable(null, "城市", "地点", VariableScope.GLOBAL)

        val actions = s.autoCmds.single().actions
        assertEquals(
            "只改真实读取：双花括号、\${...} 与不再兼容的 %{...} 必须原样保留",
            "显示 {地点} / {{城市}} / \${城市} / %{城市} / {global.地点}",
            actions[0].parameter,
        )
        assertEquals(
            "设置变量的赋值目标按全局作用域改名",
            "地点|text|上海|set|global|false",
            actions[1].parameter,
        )
    }

    @Test
    fun localRenameRewritesOnlyItsOwnAssignmentTarget() {
        val toast = item(21, "action.toast", "{城市} {rule.城市} {global.城市} {{城市}}")
        val localSet = item(22, "action.set_var", "城市|text|本地|set|local|false")
        val globalSet = item(23, "action.set_var", "global.城市|text|全局|set|global|false")
        val s = state(
            cmd(1, "甲", toast, localSet, globalSet),
            locals = mapOf(1L to listOf(local("城市"))),
        )

        s.renameVariable(1L, "城市", "地点", VariableScope.LOCAL)

        val actions = s.autoCmds.single().actions
        assertEquals("{地点} {rule.地点} {global.城市} {{城市}}", actions[0].parameter)
        assertEquals("地点|text|本地|set|local|false", actions[1].parameter)
        assertEquals("局部队列不得改全局赋值目标", "global.城市|text|全局|set|global|false", actions[2].parameter)
    }

    @Test
    fun globalRenameLeavesBareAssignmentTargetsShadowedByALocal() {
        val rule1 = cmd(
            1, "甲",
            item(31, "action.set_var", "城市|text|本地|set|local|false"),
            item(32, "action.set_var", "global.城市|text|全局|set|global|false"),
        )
        val rule2 = cmd(
            2, "乙",
            item(33, "action.set_var", "城市|text|全局|set|local|false"),
            item(34, "action.toast", "{城市}"),
        )
        val s = state(rule1, rule2, locals = mapOf(1L to listOf(local("城市"))))
        s.engineGlobals = mapOf("城市" to JsonPrimitive("北京"))

        s.renameVariable(null, "城市", "地点", VariableScope.GLOBAL)

        val first = s.autoCmds.first { it.id == 1L }.actions
        val second = s.autoCmds.first { it.id == 2L }.actions
        assertEquals("被局部遮蔽的裸赋值目标保持不动", "城市|text|本地|set|local|false", first[0].parameter)
        assertEquals("显式 global. 前缀跟随全局改名", "global.地点|text|全局|set|global|false", first[1].parameter)
        assertEquals("未遮蔽的裸赋值目标解析到全局并改名", "地点|text|全局|set|local|false", second[0].parameter)
        assertEquals("{地点}", second[1].parameter)
    }

    @Test
    fun scriptRenameLeavesLiteralsAndNativeSyntaxInPlace() {
        val js = "// {city}\n'{city}'; `{city} \${city} \${{city}}`; {city};"
        val shell = "cat <<'END'\n{city}\nEND\nprintf '%s' \"\${city}\" {city}"
        val s = state(cmd(1, "甲",
            item(41, "action.script", JsonObject(mapOf("script" to JsonPrimitive(js))).toString()),
            item(42, "action.root_shell", shell),
        ))
        s.engineGlobals = mapOf("city" to JsonPrimitive("北京"))

        s.renameVariable(null, "city", "place", VariableScope.GLOBAL)

        val actions = s.autoCmds.single().actions
        assertEquals(
            "只改 JavaScript 真正使用的 FlowGlass token",
            JsonPrimitive("// {city}\n'{city}'; `{city} \${city} \${{place}}`; {place};"),
            (Json.parseToJsonElement(actions[0].parameter) as JsonObject)["script"],
        )
        assertEquals(
            "引用型 heredoc 正文和 Shell 原生插值不变",
            "cat <<'END'\n{city}\nEND\nprintf '%s' \"\${city}\" {place}",
            actions[1].parameter,
        )
    }

    @Test
    fun renamedStructuredAssignmentStillWritesTheGlobalWhenTheNewNameIsShadowed() = runBlocking {
        val s = AppState()
        val command = s.create(auto = false)
        s.setGlobal("城市", "北京")
        s.createVariable(VariableScope.LOCAL, command.id, "地点", "text", "", "局部")
        assertEquals("夹具必须先有同名局部变量", JsonPrimitive("局部"), s.localsOf(command.id).single().initial)
        val id = newId()
        val parameter = """{"name":"城市","type":"text","value":"{城市}|{{城市}}","op":"set","scope":"global","retain":"false"}"""
        s.oneTaps[0] = command.copy(actions = listOf(item(id, "action.set_var", parameter)))
        s.bindExecutionContext(RuntimeEnvironment.getApplication())

        s.renameVariable(null, "城市", "地点", VariableScope.GLOBAL)
        val job = requireNotNull(s.execute(requireNotNull(s.find(command.id)), this))
        withTimeout(30_000) {
            while (!job.isCompleted || s.logs.isEmpty()) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        assertTrue(s.logs.first().detail, s.logs.first().ok)
        assertEquals("全局读取及写入不能被新同名局部变量遮蔽", JsonPrimitive("北京|{城市}"), s.engineGlobals["地点"])
        assertEquals(setOf("地点"), s.engineGlobals.keys)
        assertEquals(JsonPrimitive("局部"), s.localsOf(command.id).single().initial)
    }

    @Test
    fun ambiguousRuntimeLocalBindingCancelsTheWholeRename() = runBlocking {
        val (s, command) = executable(
            "action.script" to "set('rule.city', 10);",
            "action.set_var" to "city|int|1|add|global|false",
        )
        assertTrue(s.localsOf(command.id).isEmpty())
        val before = s.find(command.id)!!.actions

        s.renameVariable(null, "city", "place", VariableScope.GLOBAL)

        assertEquals("无法判定运行期局部绑定时必须整体取消，不能半改写入", before, s.find(command.id)!!.actions)
        assertEquals("改名取消后全局定义保持原名", mapOf("city" to JsonPrimitive(100)), s.engineGlobals)
        assertTrue(s.localsOf(command.id).isEmpty())
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("改名未执行"))
    }

    @Test
    fun runtimeNewLocalDoesNotCaptureAnUnshadowedOldAssignment() = runBlocking {
        val (s, command) = executable(
            "action.set_var" to "rule.place|int|10|set|local|true",
            "action.set_var" to "city|int|1|add|global|false",
        )
        assertTrue(s.localsOf(command.id).isEmpty())

        s.renameVariable(null, "city", "place", VariableScope.GLOBAL)
        s.runRenamed(command.id, this)

        assertEquals("原全局写入不能被运行期新同名局部捕获", mapOf("place" to JsonPrimitive(101)), s.engineGlobals)
        assertEquals(JsonPrimitive(10), s.localsOf(command.id).single { it.name == "place" }.initial)
    }

    @Test
    fun canceledRenameDoesNotApplyTheDialogsOtherEdits() {
        val script = "set('{global.city}', get('city') === null ? 7 : get('city') + 7);"
        val (s, command) = executable("action.script" to codeParameter("script", script))
        s.setVariableNote(null, "city", "原备注", VariableScope.GLOBAL)
        val option = VariableOption(
            name = "city",
            scope = VariableScope.GLOBAL,
            type = VariableType.TEXT,
            note = "原备注",
            value = "100",
            references = 1,
        )

        val error = s.saveVariableEdits(option, "place", VariableType.TEXT, "新备注", "101")

        assertTrue("取消改名必须返回错误阻止对话框关闭：$error", error != null && error.contains("改名未执行"))
        assertEquals("取消后不能改名或改值", mapOf("city" to JsonPrimitive(100)), s.engineGlobals)
        assertEquals("取消后不能改备注", "原备注", s.engineGlobalMeta.getValue("city").note)
        val source = (Json.parseToJsonElement(s.find(command.id)!!.actions.single().parameter) as JsonObject)["script"]
        assertEquals(JsonPrimitive(script), source)
    }

    @Test
    fun mixedJsReadAndWriteCancelsTheWholeRename() {
        val script = "set('{global.city}', get('city') === null ? 7 : get('city') + 7);"
        val (s, command) = executable("action.script" to codeParameter("script", script))

        s.renameVariable(null, "city", "place", VariableScope.GLOBAL)

        val source = (Json.parseToJsonElement(s.find(command.id)!!.actions.single().parameter) as JsonObject)["script"]
        assertEquals("读写绑定无法一起迁移时必须整体取消", JsonPrimitive(script), source)
        assertEquals(mapOf("city" to JsonPrimitive(100)), s.engineGlobals)
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("改名未执行"))
    }

    @Test
    fun jsQualifiedApiNamesFollowGlobalRenameWithoutChangingLiterals() = runBlocking {
        val script = """
            // set('{global.city}', 0);
            var city = 'native';
            var literal = `{global.city} ${'$'}{city}`;
            set('{global.city}', get("{global.city}") + 7);
            set('rule.literal', literal + '|' + '{global.city}');
            var obj = { get: function (name) { return name; } };
            set('rule.member', obj.get('{global.city}'));
        """.trimIndent()
        val (s, command) = executable("action.script" to codeParameter("script", script))
        s.createVariable(VariableScope.LOCAL, command.id, "city", "int", "", "10")
        s.createVariable(VariableScope.LOCAL, command.id, "literal", "text", "", "")
        s.createVariable(VariableScope.LOCAL, command.id, "member", "text", "", "")

        s.renameVariable(null, "city", "place", VariableScope.GLOBAL)
        s.runRenamed(command.id, this)

        assertEquals(mapOf("place" to JsonPrimitive(107)), s.engineGlobals)
        assertEquals(mapOf("city" to JsonPrimitive(10), "literal" to JsonPrimitive("{global.city} native|{global.city}"),
            "member" to JsonPrimitive("{global.city}")), s.localsOf(command.id).associate { it.name to it.initial })
        assertTrue(s.find(command.id)!!.actions.single().parameter.contains("// set('{global.city}', 0);"))
    }

    @Test
    fun javaQualifiedHostNamesFollowGlobalRenameWithoutChangingLiterals() = runBlocking {
        val code = """
            // host.setVariable("{global.city}", 0);
            Object value = host.getVariable("global.city");
            host.setVariable("{global.city}", value == null ? -1 : ((Number) value).longValue() + 7);
            host.setVariable("rule.literal", "{global.city}");
        """.trimIndent()
        val (s, command) = executable("action.java_code" to codeParameter("code", code))
        s.createVariable(VariableScope.LOCAL, command.id, "city", "int", "", "10")
        s.createVariable(VariableScope.LOCAL, command.id, "literal", "text", "", "")

        s.renameVariable(null, "city", "place", VariableScope.GLOBAL)
        s.runRenamed(command.id, this)

        assertEquals(mapOf("place" to JsonPrimitive(107)), s.engineGlobals)
        assertEquals(mapOf("city" to JsonPrimitive(10), "literal" to JsonPrimitive("{global.city}")),
            s.localsOf(command.id).associate { it.name to it.initial })
        val source = (Json.parseToJsonElement(s.find(command.id)!!.actions.single().parameter) as JsonObject)["code"]
        assertEquals(JsonPrimitive(code.replace("getVariable(\"global.city\")", "getVariable(\"global.place\")")
            .replace("setVariable(\"{global.city}\", value", "setVariable(\"{global.place}\", value")), source)
    }

    @Test
    fun renameDoesNotChangeShadowedJsCallsOrPendingJavaSource() {
        val js = """
            function get(name) { return name; }
            log(get('{global.city}'));
        """.trimIndent()
        val ambiguousJava = "host.getVariable(\"{global.city}\");"
        val java = "host.setVariable(\"{global.city}\", 7);"
        val context = RuntimeEnvironment.getApplication()
        JavaCodeGate.markPending(context, java)
        try {
            val (s, command) = executable("action.script" to js, "action.java_code" to ambiguousJava,
                "action.java_code" to codeParameter("code", java))
            s.renameVariable(null, "city", "place", VariableScope.GLOBAL)
            assertEquals(command.actions, s.find(command.id)!!.actions)
            assertTrue(JavaCodeGate.isPending(context, java))
        } finally {
            JavaCodeGate.confirm(context, java)
        }
    }

    private fun codeParameter(key: String, source: String) =
        JsonObject(mapOf(key to JsonPrimitive(source))).toString()

    private fun executable(vararg steps: Pair<String, String>): Pair<AppState, Cmd> {
        val s = AppState()
        val command = s.create(auto = false).copy(actions = steps.map { (type, parameter) ->
            item(newId(), type, parameter)
        })
        s.oneTaps[0] = command
        s.createVariable(VariableScope.GLOBAL, null, "city", "int", "", "100")
        assertEquals(JsonPrimitive(100), s.engineGlobals["city"])
        s.bindExecutionContext(RuntimeEnvironment.getApplication())
        return s to command
    }

    private suspend fun AppState.runRenamed(id: Long, scope: kotlinx.coroutines.CoroutineScope) {
        val job = requireNotNull(execute(requireNotNull(find(id)), scope))
        withTimeout(30_000) {
            while (!job.isCompleted || logs.isEmpty()) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        assertTrue(logs.first().detail, logs.first().ok)
    }
}
