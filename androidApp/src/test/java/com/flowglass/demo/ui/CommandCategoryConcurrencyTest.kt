package com.flowglass.demo.ui

import android.os.Looper
import android.util.AtomicFile
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [CommandCategoryConcurrencyTest.BlockingAtomicFile::class])
class CommandCategoryConcurrencyTest {
    @Implements(AtomicFile::class)
    class BlockingAtomicFile {
        @RealObject private lateinit var real: AtomicFile
        companion object {
            var entered: CountDownLatch? = null
            var release: CountDownLatch? = null
            var onMain: Boolean? = null
        }
        @Implementation fun startWrite(): FileOutputStream {
            onMain = Looper.myLooper() == Looper.getMainLooper()
            entered?.countDown()
            check(release?.await(5, TimeUnit.SECONDS) != false) { "测试IO闩锁超时" }
            return Shadow.directlyOn(real, AtomicFile::class.java, "startWrite")
        }
    }
    private fun finish(job: Deferred<Throwable?>): Throwable? {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!job.isCompleted && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); Thread.sleep(5)
        }
        assertTrue("分类writer必须有界完成", job.isCompleted)
        return runBlocking { job.await() }
    }
    @Test fun realBlockedWriterRecapturesRuleAndLogEditsWithoutRestoreAndStaleFlushOverwrite() {
        // AtomicFile rename-over cannot overwrite an existing file on Windows; Linux CI covers this.
        org.junit.Assume.assumeFalse(
            "AtomicFile 在 Windows 上无法覆盖已有文件，请在 Linux CI 上运行",
            System.getProperty("os.name").startsWith("Windows"),
        )
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val state = runtime.load()
        val cmd = state.create(true)
        state.rename(cmd.id, "修改前")
        state.setEnabled(cmd.id, true)
        state.setExecutionSide(cmd.id, "system")
        val epoch = state.documentEpoch
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        BlockingAtomicFile.entered = entered; BlockingAtomicFile.release = release
        try {
            val category = newCategory(true, "并发分类")
            val pending = CoroutineScope(Dispatchers.Main).async { runCatching { runtime.commitCategoryEdit(state, CategoryEdit.Add(category)) }.exceptionOrNull() }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("必须真实阻塞于AtomicFile", entered.await(2, TimeUnit.SECONDS))
            assertEquals(false, BlockingAtomicFile.onMain)
            assertTrue("写盘前不半发布", state.categories(true).isEmpty())
            state.rename(cmd.id, "并发的新标题")
            state.logs.add(RunLog(4001, "并发日志", "测试", "现在", true, Ic.Bolt, at = 1))
            runtime.requestSave { state.snapshot() }
            release.countDown()
            assertNull(finish(pending))
            val saved = CommandStore(File(ctx.filesDir, "commands.json")).load().saved!!
            assertEquals(listOf(category), saved.engineUi.categories)
            assertEquals("并发的新标题", saved.autoCmds.single().title)
            assertEquals("并发日志", saved.logs.single().title)
            assertTrue(saved.autoCmds.single().enabled)
            assertEquals("system", saved.autoCmds.single().executionSide)
            assertEquals(epoch, state.documentEpoch)
        } finally {
            release.countDown(); BlockingAtomicFile.entered = null; BlockingAtomicFile.release = null
        }
    }
    @Test fun receiptPublishesExactlyTheTrimmedNameWrittenToDisk() {
        val ctx = RuntimeEnvironment.getApplication()
        val runtime = AppRuntime.of(ctx)
        val state = runtime.load()
        val category = newCategory(false, "完整名").copy(name = " 完整名 ")
        val pending = CoroutineScope(Dispatchers.Main).async { runCatching { runtime.commitCategoryEdit(state, CategoryEdit.Add(category)) }.exceptionOrNull() }
        assertNull(finish(pending))
        val disk = CommandStore(File(ctx.filesDir, "commands.json")).load().saved!!.engineUi.categories.single()
        assertEquals("回执后的内存必须与真实磁盘一致", disk, state.categories(false).single())
        assertEquals("完整名", disk.name)
    }
}
