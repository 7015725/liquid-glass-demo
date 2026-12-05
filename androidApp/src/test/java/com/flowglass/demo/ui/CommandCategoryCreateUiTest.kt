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
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCategoryCreateUiTest {
    /** Same host limitation as CommandCategoryAssignUiTest: AtomicFile rename-over fails on Windows. */
    private fun assumeAtomicRenameWorks() = org.junit.Assume.assumeFalse(
        "AtomicFile 在 Windows 上无法覆盖已有文件，本地 Robolectric 不可用，请在 Linux CI 上运行",
        System.getProperty("os.name").startsWith("Windows"),
    )

    @Test fun failedAtomicCreationKeepsDraftAndOriginalDiskThenRetrySucceeds() {
        assumeAtomicRenameWorks()
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val state = runtime.load().apply { setEngineRunning(false); root = RootInfo(false, false, "", "", "") }
        val file = File(ctx.filesDir, "commands.json")
        CommandStore(file).also { it.load(); it.save(state.snapshot()) }
        val original = file.readBytes()
        val obstacle = File(file.path + ".new").also { it.mkdir(); File(it, "keep").writeText("keep") }
        try {
            ScreenHarness { FlowGlassApp() }.use { ui ->
                val tab = ui.nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && "一键指令" in (it.text() + it.children.flatMap { child -> child.text() }) }
                ui.touch(tab); ui.touch(ui.labelNode("新建")); ui.touch(ui.labelNode("新建分类"))
                ui.type("category-name", "失败后保留完整名"); ui.touch(ui.tagNode("category-confirm"))
                assertTrue("失败应显示真实错误而非成功关闭", ui.waitFor { ui.hasTag("category-error") })
                assertEquals("失败后保留完整名", ui.fieldText("category-name"))
                assertTrue(state.categories(false).isEmpty())
                assertTrue(original.contentEquals(file.readBytes()))
                obstacle.deleteRecursively()
                ui.touch(ui.tagNode("category-confirm"))
                assertTrue(ui.waitFor { !ui.hasTag("category-name") })
                assertEquals("失败后保留完整名", CommandStore(file).load().saved!!.engineUi.categories.single().name)
            }
        } finally { obstacle.deleteRecursively() }
    }
    @Test fun realCreateCancelValidationAndAtomicReceiptOnBothPages() {
        assumeAtomicRenameWorks()
        val ctx = RuntimeEnvironment.getApplication()
        val state = AppRuntime.of(ctx).load().apply { setEngineRunning(false); root = RootInfo(false, false, "", "", "") }
        ScreenHarness { FlowGlassApp() }.use { ui ->
            fun tab(label: String) = ui.nodes().single { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab && label in (it.text() + it.children.flatMap { child -> child.text() }) }
            fun open() { ui.touch(ui.labelNode("新建")); ui.touch(ui.labelNode("新建分类")); assertTrue("应打开真实名称草稿", ui.hasTag("category-name")) }
            for ((label, auto) in listOf("自动指令" to true, "一键指令" to false)) {
                ui.touch(tab(label))
                open(); ui.type("category-name", "取消不保存"); ui.touch(ui.tagNode("category-cancel"))
                assertTrue(state.categories(auto).isEmpty())
                open(); ui.type("category-name", "  "); ui.touch(ui.tagNode("category-confirm"))
                assertTrue(ui.hasTextContaining("分类名称不能为空")); assertTrue(state.categories(auto).isEmpty())
                ui.type("category-name", "😀".repeat(65)); ui.touch(ui.tagNode("category-confirm"))
                assertTrue(ui.hasTextContaining("分类名称最多64个字符")); assertTrue(state.categories(auto).isEmpty())
                val longName = "完整名称".repeat(12)
                ui.type("category-name", " $longName "); ui.touch(ui.tagNode("category-confirm"))
                assertTrue("等待真实 writer 回执", ui.waitFor { !ui.hasTag("category-name") })
                assertEquals(longName, state.categories(auto).single().name)
                assertEquals(longName, CommandStore(File(ctx.filesDir, "commands.json")).load().saved!!.engineUi.categories.first { it.auto == auto }.name)
                assertNull(if (auto) state.autoCategoryId else state.oneTapCategoryId)
                open(); ui.type("category-name", longName); ui.touch(ui.tagNode("category-confirm"))
                assertTrue(ui.hasTextContaining("已有同名分类")); assertEquals(1, state.categories(auto).size)
                ui.touch(ui.tagNode("category-cancel"))
            }
        }
    }
}
