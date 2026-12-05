package com.flowglass.demo.ui

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import androidx.compose.ui.semantics.*
import com.flowglass.demo.system.RootInfo
import java.io.File

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCategoryAssignUiTest {
    @Test fun androidAccessibilityLongPressAssignAndRemovePreserveRuleStateOnBothPages() {
        // AtomicFile commits by File.renameTo, which cannot overwrite an existing file on Windows.
        // The read-back check then (correctly) refuses the save. Android and the Linux CI runner
        // rename-over normally, so this flow is only meaningful there.
        org.junit.Assume.assumeFalse(
            "AtomicFile 在 Windows 上无法覆盖已有文件，本地 Robolectric 不可用，请在 Linux CI 上运行",
            System.getProperty("os.name").startsWith("Windows"),
        )
        val ctx = RuntimeEnvironment.getApplication()
        val state = AppRuntime.of(ctx).load().apply { setEngineRunning(false); root = RootInfo(false, false, "", "", "") }
        val autoCat = newCategory(true, "家中")
        val tapCat = newCategory(false, "办公")
        state.engineUi = state.engineUi.copy(categories = listOf(autoCat, tapCat))
        val autoCmd = state.create(true); state.rename(autoCmd.id, "自动样本")
        val tapCmd = state.create(false); state.rename(tapCmd.id, "一键样本")
        ScreenHarness { FlowGlassApp() }.use { ui ->
            fun tab(label: String) = ui.nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && label in (it.text() + it.children.flatMap { child -> child.text() }) }
            for ((label, id, category) in listOf(Triple("自动指令", autoCmd.id, autoCat), Triple("一键指令", tapCmd.id, tapCat))) {
                ui.touch(tab(label))
                fun longPress() {
                    val titleNode = ui.nodes().last { state.find(id)!!.title in it.text() }
                    ui.accessibilityLongPress(titleNode)
                    assertEquals("必须由Android无障碍长按事件打开", id, state.menu?.cmdId)
                    ui.pump(60)
                    assertTrue("长按菜单必须有设置分类", ui.hasLabel("设置分类"))
                    ui.touch(ui.labelNode("设置分类"))
                }
                longPress()
                assertTrue(ui.hasLabel(category.name))
                assertFalse("选择器不得列另一页目录", ui.hasTag("category-assign-${if (category.auto) tapCat.id else autoCat.id}"))
                ui.touch(ui.tagNode("category-assign-${category.id}"))
                val closed = ui.waitFor { state.categoryAssigningId == null }
                assertTrue(
                    "分类弹窗未关闭；界面文案=${ui.texts().filter { "分类" in it || "保存" in it || "校验" in it }}",
                    closed,
                )
                assertEquals(category.id, state.find(id)!!.userCategoryId)
                assertEquals(category.id, (CommandStore(File(ctx.filesDir, "commands.json")).load().saved!!.let { it.autoCmds + it.oneTaps }).first { it.id == id }.userCategoryId)
                longPress(); ui.touch(ui.tagNode("category-assign-none"))
                assertTrue(ui.waitFor { state.categoryAssigningId == null })
                assertNull(state.find(id)!!.userCategoryId)
                assertEquals(!category.auto, state.find(id)!!.enabled)
            }
            assertEquals(0, state.documentEpoch)
            assertFalse(state.running)
        }
    }
}
