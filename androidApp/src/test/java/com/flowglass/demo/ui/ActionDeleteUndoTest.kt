package com.flowglass.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActionDeleteUndoTest {
    @Test
    fun deletingABlockWithChildrenOffersTheExistingUndoBar() {
        val state = AppState()
        val cmd = state.create(auto = true)
        val blockOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "block.if" }
        val childOption = CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.toast" }
        state.addItem(cmd.id, CommandSection.ACTIONS, blockOption)
        val block = requireNotNull(state.find(cmd.id)).actions.single()
        state.addChildItem(cmd.id, block.id, null, childOption)
        val original = requireNotNull(state.find(cmd.id)).actions.single()
        assertEquals("块内子步骤应保留", 1, original.children.size)

        state.removeActionItemWithUndo(cmd.id, block.id)
        assertTrue("块应已删除", requireNotNull(state.find(cmd.id)).actions.isEmpty())
        assertEquals("撤销提示条应显示块名", block.name, state.undo?.label)

        state.undoDelete()
        val restored = requireNotNull(state.find(cmd.id)).actions.single()
        assertEquals("恢复块 id", block.id, restored.id)
        assertEquals("恢复块内子步骤", 1, restored.children.size)
    }

    @Test
    fun clearingAnEditorTitleDoesNotRaiseAnErrorForAutoOrOneTapCommands() {
        val state = AppState().apply {
            autoCmds.add(Cmd(id = 1, auto = true, ic = Ic.Bolt, title = "自动指令", desc = "", actions = emptyList()))
            oneTaps.add(Cmd(id = 2, auto = false, ic = Ic.Bolt, title = "一键指令", desc = "", actions = emptyList()))
        }
        state.openEditor(1)
        state.setTitle(1, "")
        assertEquals("自动指令", state.find(1)?.title)
        org.junit.Assert.assertNull("自动指令编辑中清空标题不应立即报错", state.editorNotice)

        state.openEditor(2)
        state.setTitle(2, "")
        assertEquals("一键指令", state.find(2)?.title)
        org.junit.Assert.assertNull("一键指令编辑中清空标题不应立即报错", state.editorNotice)
    }

    @Test
    fun readsTheVersionNameFromPackageManager() {
        val ctx: android.content.Context = org.robolectric.RuntimeEnvironment.getApplication()
        val info = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            ctx.packageManager.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        }
        assertEquals(info.versionName, appVersionName(ctx))
        assertTrue(appVersionName(ctx).isNotBlank())
    }

    @Test
    fun appearanceSettingsDefaultsPersistsAndFallsBackOnUnknown() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(ThemeMode.SYSTEM, AppearanceSettings.read(ctx))
        AppearanceSettings.write(ctx, ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, AppearanceSettings.read(ctx))
        AppearanceSettings.write(ctx, ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, AppearanceSettings.read(ctx))
        AppearanceSettings.write(ctx, ThemeMode.SYSTEM)
        assertEquals(ThemeMode.SYSTEM, AppearanceSettings.read(ctx))
        ctx.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE)
            .edit().putString("theme_mode", "future-mode").commit()
        assertEquals(ThemeMode.SYSTEM, AppearanceSettings.read(ctx))
    }

    @Test
    fun onErrorDefaultsToStopAndSurvivesDocumentRoundTrip() {
        assertEquals(com.flowglass.engine.OnError.STOP, CommandItem(1, "a", "", Ic.Bolt, "action.delay").onError)
        val cmd = Cmd(
            id = 42, auto = false, ic = Ic.Bolt, title = "任务", desc = "",
            actions = listOf(
                CommandItem(43, "开关 WiFi", "开启", Ic.Wifi, "action.wifi_switch", com.flowglass.engine.OnError.CONTINUE),
                CommandItem(44, "调节亮度", "50%", Ic.Gauge, "action.set_brightness", com.flowglass.engine.OnError.RETRY),
                CommandItem(45, "复制到剪贴板", "x", Ic.Copy, "action.copy_clipboard", com.flowglass.engine.OnError.STOP),
            ),
        )
        val document = PersistedAppState(emptyList(), listOf(cmd), emptyList(), true, 1).toRuleDocument()
        assertEquals(
            listOf(com.flowglass.engine.OnError.CONTINUE, com.flowglass.engine.OnError.RETRY, com.flowglass.engine.OnError.STOP),
            document.rules.single().actions.map { it.onError },
        )
        val restored = document.toPersistedAppState().oneTaps.single()
        assertEquals(
            listOf(com.flowglass.engine.OnError.CONTINUE, com.flowglass.engine.OnError.RETRY, com.flowglass.engine.OnError.STOP),
            restored.actions.map { it.onError },
        )
    }

    @Test
    fun anErrorFromAnActionIsRecordedAsAnInternalFailureInsteadOfCrashing() = kotlinx.coroutines.runBlocking {
        val engine = com.flowglass.demo.system.exec.ExecutionEngine(org.robolectric.RuntimeEnvironment.getApplication()) { _, _ ->
            throw AssertionError("boom")
        }
        val state = AppState().apply { bindExecutionEngine(engine) }
        val command = Cmd(
            id = 90_001, auto = false, ic = Ic.Bell, title = "错误兜底", desc = "",
            actions = listOf(CommandItem(90_002, "发送通知", "|{上一步结果}", Ic.Bell, "action.post_notification")),
        )
        state.oneTaps.add(command)
        val job = requireNotNull(state.execute(command, this, "错误测试"))
        try {
            kotlinx.coroutines.withTimeout(5_000) {
                while (state.logs.isEmpty()) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(10)
                }
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val log = state.logs.single()
            org.junit.Assert.assertFalse(log.ok)
            assertEquals("内部错误：AssertionError: boom", log.detail)
            assertEquals("内部错误：AssertionError: boom", log.steps.single().detail)
            assertEquals(3, state.executing[command.id])
            assertEquals("内部错误：AssertionError: boom", state.executionMessages[command.id])
        } finally {
            job.cancel()
        }
    }
}
