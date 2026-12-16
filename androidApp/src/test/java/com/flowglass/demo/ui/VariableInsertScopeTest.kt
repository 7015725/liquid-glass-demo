package com.flowglass.demo.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.exec.JavaCodeTask
import com.flowglass.demo.system.exec.ScriptTask
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TrialVariables
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ConditionEnvironment
import com.flowglass.engine.Conditions
import com.flowglass.engine.ParamExpansion
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.ParamTemplate
import com.flowglass.engine.RuleComponent
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/**
 * FG-EDIT-07: the picker shows a local and a global variable with the same name; the inserted
 * reference must carry the chosen scope, otherwise execution resolves the local value.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
abstract class VariableInsertScopeHarness {
    protected val options = listOf(
        VariableOption("城市", VariableScope.LOCAL, VariableType.TEXT, "局部哨兵", "局部值", 0, ownerId = 1),
        VariableOption("城市", VariableScope.GLOBAL, VariableType.TEXT, "全局哨兵", "全局值", 0),
    )

    protected val runtimeVariables = mapOf("城市" to "局部值", "rule.城市" to "局部值", "global.城市" to "全局值")
    protected val cmd = Cmd(1, false, Ic.Bolt, "合成规则", "", actions = emptyList())
    protected val environment = object : ConditionEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long) = 0
        override fun batteryPercent(): Int? = null
        override fun isCharging() = false
        override fun isScreenOn() = false
    }

    protected fun codeItem(type: String, key: String, source: String): Pair<CommandItem, com.flowglass.engine.ComponentMeta> {
        val meta = requireNotNull(BuiltInComponents.registry().find(type))
        val parameter = ParameterForm.compose(meta, mapOf(key to source, "timeout" to "5")).getOrThrow()
        return CommandItem(2, meta.name, parameter, Ic.Bolt, meta.typeId) to meta
    }

    protected fun pickCode(type: String, key: String, row: String): Pair<CommandItem, String> {
        val (item, meta) = codeItem(type, key, "")
        var value = item.parameter
        withContent { activity ->
            activity.setContent {
                ScriptActionEditorPage(item, meta, cmd, root = null, variables = options, hasOutputs = false,
                    onParameter = { value = it }, onDone = {}, onBack = {}, onOutputs = {}, onHelp = {})
            }
            pump()
            clickLabel("插入变量")
            pickRow(row)
        }
        return item.copy(parameter = value) to ParameterForm.fields(meta, value).getValue(key)
    }

    protected fun clickLabel(label: String) {
        val node = nodes().single {
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() &&
                it.config.getOrNull(SemanticsActions.OnClick) != null
        }
        assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
        pump()
    }

    protected fun withContent(block: (ComponentActivity) -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            block(controller.get())
        } finally {
            controller.get().setContent { }
            controller.pause().stop().destroy()
            ShadowChoreographer.reset()
        }
    }

    protected fun clickTag(tag: String) {
        val node = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
        pump()
    }

    protected fun pickTab(label: String) {
        val node = nodes().first {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { span -> span.text == label }
        }
        val action = generateSequence(node) { it.parent }
            .firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action }
        assertTrue(action())
        pump()
    }

    protected fun pickRow(note: String) {
        val tab = when (note) {
            "局部哨兵" -> "局部变量"
            "全局哨兵" -> "全局变量"
            else -> null
        }
        if (tab != null) pickTab(tab)
        val text = nodes().first {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { span -> span.text == note }
        }
        val action = generateSequence(text) { it.parent }
            .firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action }
        assertTrue(action())
        pump()
    }

    protected fun pump() {
        repeat(12) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            for (view in WindowInspector.getGlobalWindowViews()) {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, 1080, 1920)
                roots(view).forEach { it.measureAndLayoutForTest() }
            }
        }
    }

    private fun roots(view: View): List<ViewRootForTest> =
        (if (view is ViewRootForTest) listOf(view) else emptyList()) +
            (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

    private fun nodes(): List<SemanticsNode> {
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        return WindowInspector.getGlobalWindowViews().flatMap(::roots)
            .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
    }
}

class VariableInsertScopeTest : VariableInsertScopeHarness() {
    @Test
    fun globalChoiceInsertsTheGlobalPrefix() {
        var inserted = ""
        withContent { activity ->
            activity.setContent {
                VariableTextField("", "param-city", options, multiline = false, onValue = { inserted = it })
            }
            pump()
            clickTag("param-city-insert-variable")
            pickRow("全局哨兵")
            assertEquals("所选全局城市取值不得被同名局部遮蔽", "全局值", ParamTemplate.expand(inserted, runtimeVariables))
            assertEquals("{global.城市}", inserted)
        }
    }
}

class VariableInsertScopeLocalTest : VariableInsertScopeHarness() {
    @Test
    fun localChoiceInsertsTheRulePrefix() {
        var inserted = ""
        withContent { activity ->
            activity.setContent {
                VariableTextField("", "param-city", options, multiline = false, onValue = { inserted = it })
            }
            pump()
            clickTag("param-city-insert-variable")
            pickRow("局部哨兵")
            assertEquals("选择局部/城市 必须写入 {rule.城市}", "{rule.城市}", inserted)
            assertEquals("局部值", ParamTemplate.expand(inserted, runtimeVariables))
        }
    }
}

class VariableInsertScopeConditionTest : VariableInsertScopeHarness() {
    @Test fun conditionLeftResolvesTheSelectedGlobal() {
        val meta = requireNotNull(BuiltInComponents.registry().find("condition.variable"))
        val parameter = ParameterForm.compose(meta, mapOf("left" to "占位", "op" to "eq", "right" to "全局值")).getOrThrow()
        val item = CommandItem(2, meta.name, parameter, Ic.Bolt, meta.typeId)
        var value = parameter
        withContent { activity ->
            activity.setContent { VariableConditionEditor(meta, item, { value = it }, options) }
            pump()
            clickLabel("选择变量")
            pickRow("全局哨兵")
            val params = ParameterCodec.parseComponent(meta, value)
            val rule = RuleComponent(type = meta.typeId, params = params)
            assertTrue("比较左值必须取选中的全局变量；实际 ${params["left"]}",
                Conditions.evaluate(rule, runtimeVariables, environment, 0))
            assertEquals("{global.城市}", ParameterForm.fields(meta, value)["left"])
        }
    }
}

class VariableInsertScopeJavaScriptTest : VariableInsertScopeHarness() {
    @Test fun javaScriptEditorInsertsAScopedTokenAndRhinoReadsTheGlobal() {
        val (item, inserted) = pickCode("action.script", "script", "全局哨兵")
        assertEquals("JavaScript 插入必须携带作用域", "{global.城市}", inserted)
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val result = ScriptTask.run(context, cmd, item, TrialVariables.from(options))
        assertEquals(result.detail, StepStatus.SUCCESS, result.status)
        assertEquals("全局值", result.outputs["script.result"])
    }
}

class VariableInsertScopeJavaTest : VariableInsertScopeHarness() {
    @Test fun javaEditorInsertsAScopedHostReadAndBeanShellReadsTheLocal() {
        val (_, inserted) = pickCode("action.java_code", "code", "局部哨兵")
        assertEquals("Java 插入必须携带作用域", "host.getVariable(\"rule.城市\")", inserted)
        val (item, _) = codeItem("action.java_code", "code", "return $inserted;")
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val result = JavaCodeTask.run(context, cmd, item, TrialVariables.from(options))
        assertEquals(result.detail, StepStatus.SUCCESS, result.status)
        assertEquals("局部值", result.outputs["java.result"])
    }
}

class VariableInsertScopeShellTest : VariableInsertScopeHarness() {
    @Test fun shellEditorInsertsAScopedTokenAndTemplateReadsTheGlobal() {
        val (_, inserted) = pickCode("action.root_shell", "command", "全局哨兵")
        assertEquals("Shell 插入必须携带作用域", "{global.城市}", inserted)
        val vars = TrialVariables.from(options).forTemplate()
        val expanded = ParamTemplate.expand("echo $inserted", vars, ParamExpansion.SHELL_QUOTED)
        assertTrue("Shell 展开必须包含全局哨兵：$expanded", "'全局值'" in expanded)
        assertTrue("Shell 展开不得包含局部哨兵：$expanded", "局部值" !in expanded)
    }
}
