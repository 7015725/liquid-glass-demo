package com.flowglass.demo.ui

import android.os.Looper
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RestoreCancellationAcceptanceTest.RepairWrite::class])
class RestoreCancellationAcceptanceTest {
    @Implements(AtomicFile::class)
    class RepairWrite {
        @RealObject private lateinit var real: AtomicFile
        companion object { @Volatile var gate: (() -> Unit)? = null }

        @Implementation fun startWrite(): FileOutputStream {
            if (real.baseFile.name == "commands.json") gate?.invoke()
            return Shadow.directlyOn(real, AtomicFile::class.java, "startWrite")
        }
    }

    private val context get() = RuntimeEnvironment.getApplication()
    private val file get() = File(context.filesDir, "commands.json")
    private fun document(title: String) = AppState().apply {
        autoCmds.add(Cmd(id = 7, auto = true, ic = Ic.Bolt, title = title, desc = "", actions = emptyList(), enabled = false))
    }.snapshot()

    @Test fun acceptedHealthyRestoreOutlivesItsPage() = cancelAfterAcceptance(healthy = true)
    @Test fun acceptedProtectedRestoreOutlivesItsPage() = cancelAfterAcceptance(healthy = false)

    private fun cancelAfterAcceptance(healthy: Boolean) {
        val original = if (healthy) AppStateJson.encode(document("旧规则")) else "{ broken"
        file.writeText(original)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val live = runtime.load()
        assertEquals(healthy, runtime.canSaveForTest())
        val beforeEpoch = live.documentEpoch
        val candidate = document("已恢复")
        val text = AppStateJson.encode(candidate)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closingPage = StoredStateSession(live, runtime)
        var publishedOnMain = false
        var blockedDuringPublish = false
        var pageReportedSuccess = false
        RepairWrite.gate = {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "测试未释放修复写入" }
        }
        val page = CoroutineScope(Dispatchers.Main).async(start = CoroutineStart.UNDISPATCHED) {
            runtime.commitRestore(candidate) {
                publishedOnMain = Looper.myLooper() == Looper.getMainLooper()
                blockedDuringPublish = !runtime.canSaveForTest()
                check(file.readText() == text) { "发布前候选必须已写盘" }
                runtime.requestSave { document("发布窗口的旧快照") }
                live.replaceWith(candidate)
                live.storageError = null
            }
            pageReportedSuccess = true
        }
        try {
            assertTrue("真实修复任务必须已被写队列受理", entered.await(5, TimeUnit.SECONDS))
            assertFalse(runtime.canSaveForTest())
            closingPage.close() // ON_STOP/dispose cannot queue the old snapshot.
            page.cancel()
        } finally {
            release.countDown()
            RepairWrite.gate = null
        }
        pumpRestoreMainUntil { page.isCompleted && publishedOnMain && runtime.canSaveForTest() }
        assertTrue(page.isCancelled && page.isCompleted)
        assertFalse("已销毁的页面不能收到成功回调", pageReportedSuccess)
        assertEquals("页面已取消，写队列仍已提交候选", text, file.readText())
        assertEquals("候选已写盘，取消页面不得丢失内存发布", listOf("已恢复"), live.autoCmds.map { it.title })
        assertTrue(publishedOnMain && blockedDuringPublish)
        assertTrue(live.documentEpoch > beforeEpoch)
        assertNull(live.storageError)
        assertTrue("主线程发布后才重新开放保存", runtime.canSaveForTest())
        assertEquals(original, file.parentFile!!.listFiles()!!.single { it.name.startsWith("commands.before-repair-") }.readText())
        assertTrue(live.rename(7, "恢复后编辑"))
        StoredStateSession(live, runtime).flush()
        runBlocking { runtime.drainForTest() }
        assertEquals("恢复后编辑", CommandStore(file).load().saved!!.autoCmds.single().title)
    }

    @Test fun failedPublicationRestoresOriginalBytesAndMemoryBeforeAllowingSaves() {
        val original = AppStateJson.encode(document("旧规则"))
        file.writeText(original)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val live = runtime.load()
        val candidate = document("未发布")
        val failed = runCatching {
            awaitRestoreOnMain { runtime.commitRestore(candidate) { live.replaceWith(candidate); error("发布失败") } }
        }
        assertEquals("发布失败", failed.exceptionOrNull()?.message)
        assertEquals(original, file.readText())
        assertEquals("旧规则", live.autoCmds.single().title)
        assertTrue(runtime.canSaveForTest())
    }

    @Test fun failedRollbackDoesNotReopenOrdinarySaving() {
        file.writeText(AppStateJson.encode(document("旧规则")))
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        runtime.load()
        val candidate = document("未发布")
        val failed = runCatching {
            awaitRestoreOnMain { runtime.commitRestore(candidate) {
                check(file.parentFile!!.listFiles()!!.single { it.name.startsWith("commands.before-repair-") }.delete())
                error("发布失败")
            } }
        }
        assertNotNull(failed.exceptionOrNull())
        assertTrue(
            "回滚无法核验时必须使用专门异常",
            failed.exceptionOrNull() is RestoreRollbackUnknownException,
        )
        assertFalse(
            "磁盘状态未知时不得声称原数据未改变",
            failed.exceptionOrNull()!!.message.orEmpty().contains("原数据未改变"),
        )
        assertEquals(AppStateJson.encode(candidate), file.readText())
        assertFalse("无法核验旧字节时不能放行普通保存", runtime.canSaveForTest())
    }

    @Test fun failingConsentBookkeepingLeavesDocumentAndSavingUntouched() {
        val original = AppStateJson.encode(document("旧规则"))
        file.writeText(original)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val live = runtime.load()
        val beforeEpoch = live.documentEpoch
        val candidate = document("未发布")
        val failed = runCatching {
            awaitRestoreOnMain {
                runtime.commitRestore(candidate, beforePublish = { error("导入标记失败") }) {
                    live.replaceWith(candidate)
                }
            }
        }
        assertEquals("导入标记失败", failed.exceptionOrNull()?.message)
        assertEquals("发布前失败不得改写磁盘", original, file.readText())
        assertEquals("发布前失败不得切换文档", "旧规则", live.autoCmds.single().title)
        assertEquals("发布前失败不得推进世代或取消任务", beforeEpoch, live.documentEpoch)
        assertTrue("发布前失败必须恢复普通保存", runtime.canSaveForTest())
    }

    @Test fun failedFirstPublicationRestoresTheAbsenceOfAFile() {
        assertFalse(file.exists())
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        runtime.load()
        val failed = runCatching {
            awaitRestoreOnMain { runtime.commitRestore(document("未发布")) { error("发布失败") } }
        }
        assertEquals("发布失败", failed.exceptionOrNull()?.message)
        assertFalse("恢复前没有存档时回滚必须移除未发布的候选", file.exists())
        assertTrue(runtime.canSaveForTest())
    }
}

private fun pumpRestoreMainUntil(done: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!done() && System.nanoTime() < deadline) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(5)
    }
}

internal fun <T> awaitRestoreOnMain(block: suspend () -> T): T {
    val result = CoroutineScope(Dispatchers.Main).async(start = CoroutineStart.UNDISPATCHED) { block() }
    pumpRestoreMainUntil { result.isCompleted }
    check(result.isCompleted) { "主线程未收到恢复完成通知" }
    return runBlocking { result.await() }
}
