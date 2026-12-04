package com.flowglass.demo.ui

import android.os.Looper
import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FG-STO-04 / FG-STO-06：单指令导入必须先落盘再发布，并且追加不得停止无关的运行中指令。
 * 两条用例都走设置页使用的 [AppRuntime.commitCommandImport] 入口与真实 [CommandStore]。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandImportDurabilityTest {
    private fun command(title: String = "导入来源"): Cmd = Cmd(
        id = 900L,
        auto = true,
        ic = Ic.Bolt,
        title = title,
        desc = "描述",
        actions = listOf(CommandItem(901L, "延迟", "1 秒", Ic.Timer, "action.delay")),
        enabled = true,
    )

    private fun importOf(title: String, state: AppState): ParsedImport {
        val source = AppState().also { it.autoCmds.add(command(title)) }
        return parseImport(exportCommandJson(source, source.autoCmds.single()), state)
    }

    @Test
    fun singleCommandImportIsRefusedWhileTheStoreIsProtected() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "commands.json")
        file.writeText("{ broken", Charsets.UTF_8)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val state = runtime.load()
        assertFalse("损坏存档必须进入保护状态", runtime.canSaveForTest())
        val parsed = importOf("保护下导入", state)

        val failure = runCatching {
            awaitRestoreOnMain { runtime.commitCommandImport(state, parsed) }
        }.exceptionOrNull()

        assertNotNull("保护状态下不得报告导入成功", failure)
        assertTrue(
            "拒绝信息必须引导用户走完整备份恢复：${failure?.message}",
            failure?.message.orEmpty().contains("从备份恢复"),
        )
        assertTrue("未写入的指令不得出现在列表", state.autoCmds.isEmpty())
        assertEquals("不可读的原文件必须保留", "{ broken", file.readText(Charsets.UTF_8))
    }

    @Test
    fun singleCommandImportIsOnDiskBeforeItIsPublished() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "commands.json")
        file.delete()
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val state = runtime.load()
        assertTrue(runtime.canSaveForTest())
        val parsed = importOf("落盘后再成功", state)

        awaitRestoreOnMain { runtime.commitCommandImport(state, parsed) }

        assertEquals(1, state.autoCmds.size)
        assertTrue(
            "成功返回时指令必须已经写入磁盘",
            file.exists() && file.readText(Charsets.UTF_8).contains("落盘后再成功"),
        )
        assertEquals(
            "发布后的内存文档必须与落盘候选一致",
            AppStateJson.encode(state.snapshot()),
            file.readText(Charsets.UTF_8),
        )
        // A process restart reads the disk, not the remembered list.
        runtime.resetForTest()
        val reloaded = runtime.load()
        assertEquals(listOf("落盘后再成功"), reloaded.autoCmds.map { it.title })
    }

    @Test
    fun aFailedDurableWriteLeavesTheLiveDocumentAndTheFileUnchanged() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "commands.json")
        val existing = AppState().also {
            it.oneTaps.add(
                command("既有").copy(auto = false, triggers = emptyList(), conditions = emptyList()),
            )
        }
        file.writeText(AppStateJson.encode(existing.snapshot()), Charsets.UTF_8)
        val before = file.readText(Charsets.UTF_8)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val state = runtime.load()
        val parsed = importOf("写入失败不得发布", state)
        val folder = context.filesDir
        assertTrue("测试需要可撤销的只读目录", folder.setWritable(false))
        try {
            val failure = runCatching {
                awaitRestoreOnMain { runtime.commitCommandImport(state, parsed) }
            }.exceptionOrNull()

            assertNotNull("写盘失败必须报告失败", failure)
            assertEquals(listOf("既有"), (state.autoCmds + state.oneTaps).map { it.title })
            assertEquals("写盘失败不得改写原文件", before, file.readText(Charsets.UTF_8))
            assertTrue("失败后必须恢复普通保存", runtime.canSaveForTest())
        } finally {
            folder.setWritable(true)
        }
    }

    @Test
    fun appendingACommandKeepsUnrelatedRunningExecutionEpochAndUndo() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "commands.json")
        val existing = AppState().also {
            it.oneTaps.add(
                command("既有指令").copy(auto = false, triggers = emptyList(), conditions = emptyList()),
            )
        }
        file.writeText(AppStateJson.encode(existing.snapshot()), Charsets.UTF_8)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val state = runtime.load()
        val gate = CompletableDeferred<Unit>()
        val engine = ExecutionEngine(context) { _, _ ->
            withContext(NonCancellable) { gate.await() }
            TaskOutcome(StepStatus.SUCCESS, "完成")
        }
        state.bindExecutionEngine(engine)
        val draft = state.create(auto = false)
        state.addItem(
            draft.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" },
        )
        val runningCommand = state.find(draft.id)!!
        val job = state.execute(runningCommand, CoroutineScope(Dispatchers.Main + SupervisorJob()))!!
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, state.activeExecutionCount(runningCommand.id))
        val epoch = state.documentEpoch
        state.undo = UndoInfo(state.find(draft.id)!!, 0, label = "删除")
        val parsed = importOf("追加的指令", state)

        awaitRestoreOnMain { runtime.commitCommandImport(state, parsed) }

        assertTrue("无关的正在执行任务不得被取消", state.activeExecutionCount(runningCommand.id) > 0)
        assertEquals(1, state.executing[runningCommand.id] ?: -1)
        assertEquals("追加不得推进文档世代", epoch, state.documentEpoch)
        assertNotNull("追加不得清除撤销记录", state.undo)
        assertFalse("执行任务不得被取消", job.isCancelled)

        gate.complete(Unit)
        val deadline = System.currentTimeMillis() + 5_000
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            "等待后的动作必须继续执行并留下记录",
            state.logs.any { it.title == runningCommand.title },
        )
    }
}
