package com.flowglass.demo.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RestoreTransactionTest {
    private fun document(title: String): PersistedAppState = AppState().also {
        it.autoCmds.add(Cmd(id = 7L, auto = true, ic = Ic.Bolt, title = title, desc = "", actions = emptyList(), enabled = false))
    }.snapshot()

    @Test
    fun savesRequestedWhilePublishingCannotOverwriteTheRestoredDocument() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "commands.json")
        file.writeText("{ broken", Charsets.UTF_8)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val candidate = document("恢复后规则")
        val stale = document("旧规则")
        var publishingWindowBlocked = false

        // The app process may have loaded an empty store before this test wrote the corrupt file;
        // re-read it so the runtime really is in the blocked-after-failed-read state.
        runtime.load()
        val preserved = awaitRestoreOnMain {
            runtime.commitRestore(candidate) {
                // The document is durable here but not live yet. A lifecycle flush landing now must
                // not queue the old snapshot behind the repair task.
                publishingWindowBlocked = !runtime.canSaveForTest()
                runtime.requestSave { stale }
            }
        }

        runBlocking { runtime.drainForTest() }

        assertEquals(
            "窗口期内排队的旧快照不得覆盖恢复结果",
            AppStateJson.encode(candidate),
            file.readText(Charsets.UTF_8),
        )
        assertTrue("发布窗口内普通保存必须仍被阻断", publishingWindowBlocked)
        assertNotNull("损坏原档必须留下修复前副本", preserved)
        assertEquals("{ broken", preserved!!.readText(Charsets.UTF_8))
    }

    @Test
    fun savesRequestedWhilePublishingCannotOverwriteTheRestoredDocumentOnAHealthyStore() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "commands.json")
        val stale = document("旧规则")
        file.writeText(AppStateJson.encode(stale), Charsets.UTF_8)
        val runtime = AppRuntime.of(context)
        runtime.resetForTest()
        val candidate = document("恢复后规则")
        runtime.load()
        assertTrue("健康存档加载后应允许保存", runtime.canSaveForTest())
        var publishingWindowBlocked = false

        awaitRestoreOnMain {
            runtime.commitRestore(candidate) {
                publishingWindowBlocked = !runtime.canSaveForTest()
                runtime.requestSave { stale }
            }
        }
        runBlocking { runtime.drainForTest() }

        assertEquals(
            "健康存档下窗口期排队的旧快照不得覆盖恢复结果",
            AppStateJson.encode(candidate),
            file.readText(Charsets.UTF_8),
        )
        assertTrue("发布窗口内普通保存必须仍被阻断", publishingWindowBlocked)
        assertTrue("事务完成后必须恢复保存", runtime.canSaveForTest())
    }

    @Test
    fun restoringABackupKeepsAutomaticExecutionDisabled() {
        val state = AppState()
        val command = state.create(auto = true)
        state.setEnabled(command.id, true)
        assertTrue(state.find(command.id)!!.enabled)
        assertTrue(state.running)

        val restored = state.snapshot().disarmedAfterRestore()
        org.junit.Assert.assertFalse(restored.running)
        org.junit.Assert.assertFalse(restored.engineUi.running)
        assertTrue(restored.autoCmds.isNotEmpty())
        assertTrue(restored.autoCmds.none { it.enabled })
    }

    @Test
    fun restoreReservesEveryRestoredIdBeforeAllocatingNewObjects() {
        val high = newId() + 5000
        val doc = PersistedAppState(
            autoCmds = listOf(
                Cmd(
                    id = high, auto = true, ic = Ic.Bolt, title = "恢复的指令", desc = "",
                    triggers = listOf(CommandItem(high + 10, "WiFi", "connected|", Ic.Wifi, "trigger.wifi")),
                    actions = listOf(CommandItem(high + 11, "执行 Shell(Root)", "echo hi", Ic.Terminal, "action.root_shell")),
                    enabled = false,
                ),
            ),
            oneTaps = emptyList(),
            logs = listOf(RunLog(high + 20, "恢复的日志", "测试", "10:00", true, Ic.Bolt)),
            running = false,
            mode = 1,
        )
        val state = AppState()
        val restoredMax = (doc.autoCmds.map { it.id } +
            doc.autoCmds.flatMap { it.triggers + it.conditions + it.actions }.map { it.id } +
            doc.logs.map { it.id }).max()
        state.replaceWith(doc)
        val allocated = newId()
        assertTrue("恢复后分配的新 ID 不能与恢复的对象重合", allocated > restoredMax)
        val liveIds = (state.autoCmds.flatMap { cmd ->
            listOf(cmd.id) + (cmd.triggers + cmd.conditions + cmd.actions).map { it.id }
        } + state.logs.map { it.id }).toSet()
        assertTrue("新 ID 必须未在恢复的文档中使用", allocated !in liveIds)
    }

    private fun replacement(): PersistedAppState {
        val cmd = Cmd(
            id = 7, auto = false, ic = Ic.Bolt, title = "恢复后", desc = "",
            actions = listOf(CommandItem(8, "延迟", "1", Ic.Timer, "action.delay")),
        )
        return PersistedAppState(emptyList(), listOf(cmd), emptyList(), true, 1)
    }

    @Test
    fun restoreAdvancesEpochDropsTransientStateAndClearsBadgesAndPayloads() {
        val state = AppState()
        val before = state.documentEpoch
        state.undo = UndoInfo(state.create(auto = false), 0, label = "删除")
        state.historyOpen = true
        state.executing[7] = 1
        state.executionMessages[7] = "运行中"
        state.pendingExportText = "old export"
        state.pendingShareJson = "old share"
        state.sharingCmdId = 7L

        state.replaceWith(replacement())

        assertTrue("恢复必须开启新世代", state.documentEpoch > before)
        org.junit.Assert.assertNull("旧撤销会指回被替换的文档", state.undo)
        org.junit.Assert.assertFalse("恢复后不应保留历史面板", state.historyOpen)
        assertEquals("恢复后", state.oneTaps.single().title)
        assertTrue(state.executing.isEmpty())
        assertTrue(state.executionMessages.isEmpty())
        org.junit.Assert.assertNull(state.pendingExportText)
        org.junit.Assert.assertNull(state.pendingShareJson)
        org.junit.Assert.assertNull(state.sharingCmdId)
    }

    @Test
    fun aStaleRunCannotWriteLogsOrRefreshLastRunAndStaleVariableWriterIsDropped() {
        val context = RuntimeEnvironment.getApplication()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val engine = com.flowglass.demo.system.exec.ExecutionEngine(context) { _, _ ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            com.flowglass.demo.system.exec.TaskOutcome(com.flowglass.demo.system.exec.StepStatus.SUCCESS, "完成")
        }
        val state = AppState()
        state.bindExecutionEngine(engine)
        val cmd = state.create(auto = false)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.delay" },
        )
        val running = state.find(cmd.id)!!
        val job = state.execute(running, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob()))!!
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val writer = requireNotNull(engine.variableWriter)
        val stale = state.documentEpoch
        state.replaceWith(replacement())
        gate.complete(Unit)
        val deadline = System.currentTimeMillis() + 5_000
        while (!job.isCompleted && System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("旧执行的日志不得进入恢复后的文档", state.logs.isEmpty())
        assertEquals("从未", state.oneTaps.single().lastRun)

        writer("rule-x", emptyMap(), mapOf("late" to 1), stale)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("旧世代的变量写入必须丢弃", state.engineGlobals["late"] == null)

        writer("rule-x", emptyMap(), mapOf("fresh" to 2), state.documentEpoch)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, (state.engineGlobals["fresh"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
    }
}
