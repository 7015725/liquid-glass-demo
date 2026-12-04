package com.flowglass.demo.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.RootInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class OverviewTopBarActionsTest {
    @Test fun overviewHasNoSearchOrCreateInitiallyOrAfterReturningFromCommandPages() {
        val state = AppRuntime.of(RuntimeEnvironment.getApplication()).load().apply {
            setEngineRunning(false)
            root = RootInfo(false, false, "", "", "")
        }
        ScreenHarness { FlowGlassApp() }.use { ui ->
            fun tab(label: String) = ui.nodes().single {
                it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                    label in (it.text() + it.children.flatMap { child -> child.text() })
            }
            fun assertOverviewHasNoActions() {
                assertTrue("必须实际位于概览页", tab("概览").config[SemanticsProperties.Selected])
                assertFalse("概览页不得渲染右上新建按钮", ui.hasTag("command-create"))
                assertFalse("概览页不得渲染右上搜索按钮", ui.hasLabel("搜索"))
            }
            assertOverviewHasNoActions()
            for (label in listOf("自动指令", "一键指令")) {
                ui.touch(tab(label))
                assertTrue("指令页保留新建按钮", ui.hasTag("command-create"))
                assertTrue("指令页保留搜索按钮", ui.hasLabel("搜索"))
                ui.touch(ui.labelNode("搜索"))
                assertEquals("保留当前页搜索行为", "", state.query)
                assertTrue(tab(label).config[SemanticsProperties.Selected])
                ui.activity.onBackPressedDispatcher.onBackPressed()
                ui.pump()
                assertNull(state.query)
                ui.touch(tab("概览"))
                assertOverviewHasNoActions()
            }
            assertNull(state.editing)
            assertTrue(state.autoCmds.isEmpty())
            assertTrue(state.oneTaps.isEmpty())
        }
    }
}
