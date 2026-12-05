package com.flowglass.demo.ui

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlinx.coroutines.*
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandCategoryTransactionTest {
    private fun await(block: suspend () -> Unit): Throwable? {
        val job = CoroutineScope(Dispatchers.Main).async { runCatching { block() }.exceptionOrNull() }
        val end = System.nanoTime() + 5_000_000_000
        while (!job.isCompleted && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); Thread.sleep(5)
        }
        assertTrue("writer 必须有界返回", job.isCompleted)
        return runBlocking { job.await() }
    }
    @Test fun receiptMeansRealAtomicReadbackAndNoRestoreSideEffects() {
        // AtomicFile rename-over cannot overwrite an existing file on Windows; Linux CI covers this.
        org.junit.Assume.assumeFalse(
            "AtomicFile 在 Windows 上无法覆盖已有文件，请在 Linux CI 上运行",
            System.getProperty("os.name").startsWith("Windows"),
        )
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val state = runtime.load()
        val cmd = state.create(true)
        state.rename(cmd.id, "原指令")
        state.setEnabled(cmd.id, true)
        state.setExecutionSide(cmd.id, "system")
        state.executing[cmd.id] = 1
        val epoch = state.documentEpoch
        val category = newCategory(true, " 家中 ")
        assertNull(await { runtime.commitCategoryEdit(state, CategoryEdit.Add(category)) })
        val file = File(ctx.filesDir, "commands.json")
        assertTrue("返回成功必须已真实落盘", file.isFile)
        assertEquals(listOf(category), CommandStore(file).load().saved!!.engineUi.categories)
        assertNull(await { runtime.commitCategoryEdit(state, CategoryEdit.Assign(cmd.id, category.id)) })
        assertEquals(category.id, CommandStore(file).load().saved!!.autoCmds.single().userCategoryId)
        assertEquals(epoch, state.documentEpoch)
        assertEquals(1, state.executing[cmd.id])
        assertTrue(state.running)
        assertTrue(state.find(cmd.id)!!.enabled)
        assertEquals("system", state.find(cmd.id)!!.executionSide)
        assertFalse(ctx.filesDir.listFiles().orEmpty().any { it.name.contains("before-repair") })
    }
    @Test fun failedWriteDoesNotPublishOrReturnSuccessAndKeepsOriginalBytes() {
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val state = runtime.load()
        val file = File(ctx.filesDir, "commands.json")
        CommandStore(file).also { it.load(); it.save(state.snapshot()) }
        val before = file.readBytes()
        val obstacle = File(file.path + ".new").also { it.mkdir(); File(it, "keep").writeText("keep") }
        val category = newCategory(false, "不应发布")
        try {
            val failure = await { runtime.commitCategoryEdit(state, CategoryEdit.Add(category)) }
            assertTrue("原子写失败必须返回失败", failure is java.io.IOException)
            assertTrue(state.categories(false).isEmpty())
            assertTrue(before.contentEquals(file.readBytes()))
            assertTrue(runtime.canSaveForTest())
            assertEquals("keep", File(obstacle, "keep").readText())
        } finally { obstacle.deleteRecursively() }
    }
    @Test fun failedInitialReadRejectsCategoryWithoutChangingRetainedBytes() {
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val file = File(ctx.filesDir, "commands.json").apply { writeText("{broken original}") }
        val bytes = file.readBytes()
        runtime.resetForTest()
        val state = runtime.load()
        assertFalse("夹具必须已处于读失败封锁", runtime.canSaveForTest())
        assertNotNull(state.storageError)
        val failure = await { runtime.commitCategoryEdit(state, CategoryEdit.Add(newCategory(false, "不能保存"))) }
        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("分类未保存"))
        assertTrue(state.categories(false).isEmpty())
        assertTrue(bytes.contentEquals(file.readBytes()))
        assertFalse(runtime.canSaveForTest())
    }
    @Test fun namesUseCodePointsAndPageLocalCaseInsensitiveIdentity() {
        val cat = newCategory(true, " 家中 ")
        assertEquals("家中", cat.name)
        assertNull(categoryNameProblem("😀".repeat(64), true, listOf(cat)))
        assertEquals("分类名称最多64个字符", categoryNameProblem("😀".repeat(65), true, emptyList()))
        assertEquals("分类名称不能为空", categoryNameProblem("  \n ", true, emptyList()))
        assertNotNull(categoryNameProblem("home", true, listOf(newCategory(true, "Home"))))
        assertNull(categoryNameProblem("home", false, listOf(newCategory(true, "Home"))))
    }
}
