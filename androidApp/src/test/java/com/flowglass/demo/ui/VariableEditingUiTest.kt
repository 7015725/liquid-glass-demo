package com.flowglass.demo.ui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.engine.VariableScope
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VariableEditingUiTest {
    @Test fun quickAddGlobalAfterDeletionPreservesTheRemainingVariable() = quickAdd(VariableScope.GLOBAL)
    @Test fun quickAddLocalAfterDeletionPreservesTheRemainingVariable() = quickAdd(VariableScope.LOCAL)

    @Test fun variablePanelShowsTheCurrentUserFacingSyntax() {
        val state = AppState()
        val command = state.create(auto = false)
        withContent({ androidx.compose.foundation.layout.Column { VariablePanel(state, command) } }) {
            val copy = nodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .joinToString("\n") { it.text }
            assertTrue("变量面板应说明当前指令作用域", copy.contains("{rule.名字}"))
            assertTrue("变量面板应说明全局作用域", copy.contains("{global.名字}"))
            assertFalse("不应再宣传运行期内部作用域", copy.contains("{run.变量名}"))
        }
    }

    private fun quickAdd(scope: VariableScope) {
        val state = AppState()
        val command = state.create(auto = false)
        state.addItem(command.id, CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" })
        val global = scope == VariableScope.GLOBAL
        val prefix = if (global) "g" else "var"
        val owner = if (global) null else command.id
        state.createVariable(scope, owner, "${prefix}1", "text", "", "")
        state.createVariable(scope, owner, "${prefix}2", "int", "保留备注", "27")
        withContent({ androidx.compose.foundation.layout.Column { VariablePanel(state, command) } }) {
            click("删除变量${prefix}1")
            click(if (global) "添加全局变量" else "添加指令变量")
        }
        val retained = if (global) state.engineGlobals["${prefix}2"]
            else state.localsOf(command.id).single { it.name == "${prefix}2" }.initial
        assertEquals("新增不能覆盖原值", JsonPrimitive(27), retained)
        val saved = AppState(AppStateJson.decode(AppStateJson.encode(state.snapshot())))
        val rows = VariableCatalog.forManager(saved).filter { it.scope == scope && it.ownerId == owner }
        val kept = rows.single { it.name == "${prefix}2" }
        assertEquals("新增不能覆盖原值", "27", kept.value)
        assertEquals("保留备注", kept.note)
        assertEquals(com.flowglass.engine.VariableType.INT, kept.type)
        val added = rows.single { it.name != kept.name }
        assertTrue(added.name.startsWith(prefix))
        assertEquals("", added.value)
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
    }

    private fun withContent(page: @Composable () -> Unit, block: () -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            controller.get().setContent(content = page)
            pump()
            block()
        } finally {
            controller.get().setContent { }
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun roots(view: View): List<ViewRootForTest> =
        (if (view is ViewRootForTest) listOf(view) else emptyList()) +
            (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

    // Detail dialogs have a separate window from the hosting activity.
    private fun pump() {
        repeat(8) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            for (view in WindowInspector.getGlobalWindowViews()) {
                view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 1080, 1920)
                roots(view).forEach { it.measureAndLayoutForTest() }
            }
        }
    }

    private fun nodes(): List<SemanticsNode> {
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        return WindowInspector.getGlobalWindowViews().flatMap(::roots)
            .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
    }

    private fun click(label: String) {
        val node = nodes().first { label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } }
        val action = generateSequence(node) { it.parent }.firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action }
        assertTrue(action()); pump()
    }
}
