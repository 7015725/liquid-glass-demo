package com.flowglass.demo.ui

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import androidx.compose.ui.semantics.*
import com.flowglass.demo.system.RootInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCategoryMenuTest {
    @Test fun rootMenuOutsideBackRepeatedPlusAndNavigationDismissWithoutCreating() {
        val state = AppRuntime.of(RuntimeEnvironment.getApplication()).load().apply {
            setEngineRunning(false); root = RootInfo(false, false, "", "", "")
        }
        ScreenHarness { FlowGlassApp() }.use { ui ->
            fun tab(label: String) = ui.nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && label in (it.text() + it.children.flatMap { child -> child.text() }) }
            for (page in listOf("自动指令", "一键指令")) {
                ui.touch(tab(page)); ui.touch(ui.tagNode("command-create")); ui.pump(60)
                assertTrue(ui.hasTag("command-create-menu"))
                ui.touch(ui.tagNode("command-create"))
                assertTrue("再次触摸原＋不能关闭又重开", ui.waitFor { !ui.hasTag("command-create-menu") })
                ui.touch(ui.tagNode("command-create")); ui.activity.onBackPressedDispatcher.onBackPressed(); ui.pump()
                assertTrue("系统返回关闭", ui.waitFor { !ui.hasTag("command-create-menu") })
                ui.touch(ui.tagNode("command-create")); ui.touch(ui.tagNode("command-create-dismiss"))
                assertTrue("外部触摸关闭", ui.waitFor { !ui.hasTag("command-create-menu") })
                ui.touch(ui.tagNode("command-create")); ui.touch(tab("概览")); ui.touch(tab("概览"))
                assertTrue("切页不遗留菜单", ui.waitFor { !ui.hasTag("command-create-menu") })
                assertNull(state.editing)
            }
            assertTrue(state.autoCmds.isEmpty()); assertTrue(state.oneTaps.isEmpty())
        }
    }
    @Test fun rootPlusOpensPageSpecificMenuBeforeOriginalCreateChain() {
        val state = AppRuntime.of(RuntimeEnvironment.getApplication()).load().apply {
            setEngineRunning(false); root = RootInfo(false, false, "", "", "")
        }
        ScreenHarness { FlowGlassApp() }.use { ui ->
            fun tab(label: String) = ui.nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && label in (it.text() + it.children.flatMap { child -> child.text() }) }
            assertTrue("夹具必须已进入根 App", ui.hasTag("bottom-navigation"))
            ui.touch(tab("自动指令"))
            ui.touch(ui.labelNode("新建")); ui.pump(60)
            assertNull("＋必须先开菜单，不能直接创建", state.editing)
            assertTrue(ui.hasLabel("新建自动指令"))
            assertTrue(ui.hasLabel("新建分类"))
            assertFalse(ui.hasLabel("新建一键指令"))
            ui.touch(ui.labelNode("新建自动指令"))
            assertNotNull(state.editing)
            assertFalse(state.find(state.editing!!)!!.enabled)
            state.closeEditor(); ui.pump()
            assertTrue(state.autoCmds.isEmpty())
            ui.touch(tab("一键指令"))
            ui.touch(ui.labelNode("新建")); ui.pump(60)
            assertTrue(ui.hasLabel("新建一键指令"))
            assertFalse(ui.hasLabel("新建自动指令"))
            ui.touch(ui.labelNode("新建一键指令"))
            assertNotNull(state.editing)
            assertTrue(state.find(state.editing!!)!!.enabled)
            assertNull(state.find(state.editing!!)!!.userCategoryId)
            state.closeEditor(); ui.pump()
            assertTrue(state.oneTaps.isEmpty())
        }
    }
}
