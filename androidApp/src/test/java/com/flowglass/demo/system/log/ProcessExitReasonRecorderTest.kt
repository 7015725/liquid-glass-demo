package com.flowglass.demo.system.log

import android.app.Application
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import com.flowglass.demo.system.exec.ScriptCrashBreadcrumb
import com.flowglass.demo.system.exec.ScriptOperationSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ProcessExitReasonRecorderTest {
    @get:Rule
    val temp = TemporaryFolder()

    @After
    fun tearDown() {
        FlowLog.resetForTest()
        CrashLogHandler.resetForTest()
        val app = RuntimeEnvironment.getApplication()
        ProcessExitReasonRecorder.resetForTest(app)
        ScriptCrashBreadcrumb.resetForTest(app)
    }

    private fun installCrashCapture(): Pair<DiagnosticLogStore, File> {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply { crashLogEnabled = true }
        val rootDir = temp.newFolder("exit-logs-${System.nanoTime()}")
        val store = DiagnosticLogStore(
            rootDir = rootDir,
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        val crashDir = store.channelDir(DiagnosticChannel.CRASH)
        val handler = CrashLogHandler(
            crashDir = crashDir,
            enabledProvider = { settings.crashLogEnabled },
            previous = null,
            appVersion = "0.8.0-test",
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
        )
        FlowLog.install(store, handler)
        return store to crashDir
    }

    @Test
    fun recordsNativeCrashAnrAndForegroundOomWithRedactedTraceAndDeduplicates() {
        val app = RuntimeEnvironment.getApplication()
        val (store, _) = installCrashCapture()
        try {
            // Simulated Android Tombstone protobuf bytes with binary framing + readable native frames + secret.
            val binaryTombstone = byteArrayOf(0x08, 0x0b, 0x12, 0x20, 0x00, 0x01) +
                "SIGSEGV /data/app/lib/arm64/liboniguruma.so OnigNative.match Authorization: Bearer secret-jwt-123".toByteArray() +
                byteArrayOf(0x00, 0x1a, 0x05)
            val anrTrace = """
                "main" prio=5 tid=1 Runnable
                  at com.flowglass.demo.ui.editor.SoraCodeEditor.invoke(SoraEditorHost.kt:424)
                  Authorization: Bearer secret-anr-456
            """.trimIndent().toByteArray()

            val exits = listOf(
                // Benign user swipe -> MUST skip
                ProcessExitSnapshot(
                    timestampMs = 1_700_000_001_000L,
                    pid = 1001,
                    processName = "com.flowglass.demo",
                    reason = ApplicationExitInfo.REASON_USER_REQUESTED,
                    status = 0,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                    pssKb = 80_000L,
                    rssKb = 120_000L,
                    description = "remove task",
                    traceBytes = null,
                ),
                // Background LMK -> MUST skip
                ProcessExitSnapshot(
                    timestampMs = 1_700_000_002_000L,
                    pid = 1002,
                    processName = "com.flowglass.demo",
                    reason = ApplicationExitInfo.REASON_LOW_MEMORY,
                    status = 9,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                    pssKb = 90_000L,
                    rssKb = 130_000L,
                    description = "lmk cached",
                    traceBytes = null,
                ),
                // Native crash (SIGSEGV) -> MUST record with readable redacted tombstone summary
                ProcessExitSnapshot(
                    timestampMs = 1_700_000_003_000L,
                    pid = 1003,
                    processName = "com.flowglass.demo",
                    reason = ApplicationExitInfo.REASON_CRASH_NATIVE,
                    status = 11,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                    pssKb = 150_000L,
                    rssKb = 220_000L,
                    description = "Native crash: Segmentation fault",
                    traceBytes = binaryTombstone,
                ),
                // ANR -> MUST record with redacted UTF-8 trace
                ProcessExitSnapshot(
                    timestampMs = 1_700_000_004_000L,
                    pid = 1004,
                    processName = "com.flowglass.demo",
                    reason = ApplicationExitInfo.REASON_ANR,
                    status = 0,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                    pssKb = 140_000L,
                    rssKb = 210_000L,
                    description = "Input dispatching timed out",
                    traceBytes = anrTrace,
                ),
                // Foreground OOM -> MUST record
                ProcessExitSnapshot(
                    timestampMs = 1_700_000_005_000L,
                    pid = 1005,
                    processName = "com.flowglass.demo",
                    reason = ApplicationExitInfo.REASON_LOW_MEMORY,
                    status = 9,
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
                    pssKb = 512_000L,
                    rssKb = 700_000L,
                    description = "foreground oom kill",
                    traceBytes = null,
                ),
            )

            val firstCount = ProcessExitReasonRecorder.recordSnapshots(
                context = app,
                snapshots = exits,
                leftoverBreadcrumb = ScriptOperationSnapshot(
                    kind = "editor.script",
                    label = "JAVA",
                    scriptLength = 4_200,
                    startedAtMs = 1_700_000_004_500L,
                ),
            )
            assertEquals("应只记录 Native/ANR/前台 OOM 三条异常退出", 3, firstCount)

            // Re-running with the same historical list must record 0 duplicates.
            val secondCount = ProcessExitReasonRecorder.recordSnapshots(
                context = app,
                snapshots = exits,
                leftoverBreadcrumb = null,
            )
            assertEquals(0, secondCount)

            val text = store.readChannelTail(DiagnosticChannel.CRASH).lines.joinToString("\n") { it.text }
            assertTrue("应包含 Native 崩溃原因：$text", text.contains("CRASH_NATIVE"))
            assertTrue("应提取 Native 符号片段：$text", text.contains("liboniguruma.so"))
            assertTrue("应包含 ANR 堆栈：$text", text.contains("SoraCodeEditor"))
            assertTrue("应包含前台 OOM 记录：$text", text.contains("LOW_MEMORY"))
            assertTrue("应关联残留脚本编辑器面包屑：$text", text.contains("editor.script(JAVA, chars=4200)"))
            assertFalse("不得把用户划掉任务当成崩溃：$text", text.contains("remove task"))
            assertFalse("不得把后台缓存 LMK 当成崩溃：$text", text.contains("lmk cached"))
            assertFalse("Native tombstone 凭据必须脱敏：$text", text.contains("secret-jwt-123"))
            assertFalse("ANR 堆栈凭据必须脱敏：$text", text.contains("secret-anr-456"))
        } finally {
            store.close()
        }
    }

    @Test
    fun leftoverExecutionBreadcrumbRecordsCrashEvenWithoutExitInfoWhileEditorAloneDoesNot() {
        val app = RuntimeEnvironment.getApplication()
        val (store, _) = installCrashCapture()
        try {
            // Editor breadcrumb alone with no abnormal exit info (e.g. user swiped app from Recents) -> 0
            val editorOnly = ProcessExitReasonRecorder.recordSnapshots(
                context = app,
                snapshots = emptyList(),
                leftoverBreadcrumb = ScriptOperationSnapshot("editor.script", "JAVASCRIPT", 500, 1_000L),
            )
            assertEquals(0, editorOnly)

            // Script execution breadcrumb with no exit info -> 1 fallback crash entry
            val scriptCrash = ProcessExitReasonRecorder.recordSnapshots(
                context = app,
                snapshots = emptyList(),
                leftoverBreadcrumb = ScriptOperationSnapshot("action.script", "测试脚本", 3_400, 2_000L),
            )
            assertEquals(1, scriptCrash)

            val text = store.readChannelTail(DiagnosticChannel.CRASH).lines.joinToString("\n") { it.text }
            assertTrue("应记录脚本执行期间进程异常退出：$text", text.contains("action.script(测试脚本, chars=3400)"))
        } finally {
            store.close()
        }
    }

    @Test
    fun scriptCrashBreadcrumbPersistsAndClearsAcrossEnterExit() {
        val app = RuntimeEnvironment.getApplication()
        ScriptCrashBreadcrumb.resetForTest(app)
        ScriptCrashBreadcrumb.markEnter(app, kind = "action.root_shell", label = "采集环境", scriptLength = 128)
        val active = ScriptCrashBreadcrumb.peekActive()
        assertEquals("action.root_shell", active?.kind)
        assertEquals("采集环境", active?.label)
        // Simulate process death by clearing memory only; persisted breadcrumb must be consumed once.
        ScriptCrashBreadcrumb.resetMemoryOnlyForTest()
        val leftover = ScriptCrashBreadcrumb.consumeLeftover(app)
        assertEquals("action.root_shell", leftover?.kind)
        assertEquals(128, leftover?.scriptLength)
        assertEquals(null, ScriptCrashBreadcrumb.consumeLeftover(app))
    }

    @Test
    fun tombstoneProtoDecoderSurfacesCrashingThreadAndAbortMessageFirst() {
        // Build a valid Tombstone protobuf where 10 idle threads appear BEFORE the crashing thread.
        val out = java.io.ByteArrayOutputStream()
        fun writeVarint(buf: java.io.ByteArrayOutputStream, value: Long) {
            var v = value
            while (true) {
                if ((v and 0x7FL.inv()) == 0L) {
                    buf.write(v.toInt())
                    return
                }
                buf.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
        }
        fun writeVarintField(buf: java.io.ByteArrayOutputStream, field: Int, value: Long) {
            writeVarint(buf, ((field shl 3) or 0).toLong())
            writeVarint(buf, value)
        }
        fun writeBytesField(buf: java.io.ByteArrayOutputStream, field: Int, data: ByteArray) {
            writeVarint(buf, ((field shl 3) or 2).toLong())
            writeVarint(buf, data.size.toLong())
            buf.write(data)
        }
        fun encodeFrame(relPc: Long, func: String, offset: Long, file: String): ByteArray {
            val f = java.io.ByteArrayOutputStream()
            writeVarintField(f, 1, relPc)
            writeBytesField(f, 4, func.toByteArray())
            writeVarintField(f, 5, offset)
            writeBytesField(f, 6, file.toByteArray())
            return f.toByteArray()
        }
        fun encodeThreadMapEntry(tid: Long, name: String, frames: List<ByteArray>): ByteArray {
            val t = java.io.ByteArrayOutputStream()
            writeVarintField(t, 1, tid)
            writeBytesField(t, 2, name.toByteArray())
            frames.forEach { writeBytesField(t, 4, it) }
            val entry = java.io.ByteArrayOutputStream()
            writeVarintField(entry, 1, tid)
            writeBytesField(entry, 2, t.toByteArray())
            return entry.toByteArray()
        }

        writeVarintField(out, 5, 2199L) // pid
        writeVarintField(out, 6, 2835L) // crashing tid
        val signal = java.io.ByteArrayOutputStream().apply {
            writeBytesField(this, 2, "SIGABRT".toByteArray())
            writeBytesField(this, 4, "SI_QUEUE".toByteArray())
        }.toByteArray()
        writeBytesField(out, 10, signal)
        writeBytesField(out, 14, "FORTIFY: pthread_mutex_lock called on a destroyed mutex".toByteArray())
        // 10 distractor threads before the crashing thread
        for (i in 1..10) {
            val filler = List(15) { encodeFrame(0x1000L + it, "idle_wait_$i", 8L, "/system/lib64/libc.so") }
            writeBytesField(out, 16, encodeThreadMapEntry(100L + i, "idle-$i", filler))
        }
        // Crashing thread placed last
        writeBytesField(
            out,
            16,
            encodeThreadMapEntry(
                2835L,
                "AsyncAnalyzer-5",
                listOf(
                    encodeFrame(0x2786fL, "Java_io_github_rosemoe_oniguruma_OnigNative_nRegexSearchBatch", 239L, "liboniguruma-binding.so"),
                ),
            ),
        )

        val summary = ProcessExitReasonRecorder.extractTraceSummary(out.toByteArray())!!
        assertTrue("应解析为 tombstone 摘要：$summary", summary.contains("[native tombstone]"))
        assertTrue("应包含信号：$summary", summary.contains("SIGABRT (SI_QUEUE)"))
        assertTrue("应包含 abort message：$summary", summary.contains("destroyed mutex"))
        assertTrue("应优先输出崩溃线程：$summary", summary.contains("crashing thread: AsyncAnalyzer-5 (tid=2835)"))
        assertTrue("应包含崩溃帧：$summary", summary.contains("nRegexSearchBatch+239"))
        assertFalse("不应被无关线程淹没：$summary", summary.contains("idle_wait_1"))
    }
}
