package com.flowglass.demo.ui

import com.flowglass.demo.system.trigger.toSystemRuleEntry
import com.flowglass.engine.RuleUiMetadata
import com.flowglass.engine.trigger.SystemActionWhitelist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * 引擎运行状态仍随文档保存，供系统侧和恢复流程使用；概览页已不再提供手动暂停开关。
 * 旧存档里的 running=false 会在运行时载入时恢复为常开。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineRunningPersistenceTest {

    private fun sample(running: Boolean) = PersistedAppState(
        autoCmds = listOf(
            Cmd(
                id = 1, auto = true, ic = Ic.Bolt, title = "按键测试", desc = "",
                triggers = listOf(CommandItem(2, "按键", "24 | 开启", Ic.Bolt, "trigger.key_event")),
                actions = listOf(
                    CommandItem(3, "Toast 提示", "提示 {按键码2}{按键名称2}", Ic.Message, "action.toast"),
                ),
            ),
        ),
        oneTaps = emptyList(),
        logs = emptyList(),
        running = running,
        mode = 1,
        engineUi = RuleUiMetadata(running = running, mode = 1),
    )

    @Test
    fun runningTrueSurvivesTheDocumentRoundTrip() {
        val document = sample(true).toRuleDocument()
        assertTrue("the document must carry running=true", document.ui.running)
        assertTrue(document.toPersistedAppState().running)
    }

    @Test
    fun runningFalseAlsoRoundTrips() {
        assertEquals(false, sample(false).toRuleDocument().toPersistedAppState().running)
    }

    @Test
    fun theJsonEncodeDecodeKeepsItToo() {
        val json = AppStateJson.encode(sample(true))
        val decoded = AppStateJson.decode(json)
        assertTrue(decoded.running)
        assertTrue(decoded.engineUi.running)
    }

    @Test
    fun loadingARuntimeDocumentResumesALegacyPause() {
        val ctx = RuntimeEnvironment.getApplication()
        val file = File(ctx.filesDir, "commands.json")
        CommandStore(file).also {
            it.load()
            it.save(sample(false))
        }
        val runtime = AppRuntime.of(ctx)
        runtime.resetForTest()

        val state = runtime.load()

        assertTrue("旧存档里的手动暂停必须被常开引擎恢复", state.running)
        assertTrue("恢复后必须有运行起点", state.engineStartedAt > 0L)
    }

    @Test
    fun executionSidePersistsAndResolvesSystemVsAppSideSafely() {
        fun keyRule(side: String, actionType: String = "action.delay") = Cmd(
            id = 7, auto = true, ic = Ic.Bolt, title = "音量上", desc = "",
            triggers = listOf(CommandItem(8, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
            actions = listOf(CommandItem(9, "动作", "100 毫秒", Ic.Bolt, actionType)),
            executionSide = side,
        )
        val doc = PersistedAppState(listOf(keyRule("app")), emptyList(), emptyList(), true, 1).toRuleDocument()
        assertEquals("app", doc.rules.single().executionSide)
        assertEquals("app", doc.toPersistedAppState().autoCmds.single().executionSide)
        assertEquals("auto", Cmd(id = 1, auto = true, ic = Ic.Bolt, title = "t", desc = "", actions = emptyList()).executionSide)

        assertEquals("system", keyRule("auto").toSystemRuleEntry().executionSide)
        assertEquals("app", keyRule("app").toSystemRuleEntry().executionSide)

        val fallback = keyRule("system", actionType = "action.post_notification").toSystemRuleEntry()
        assertEquals("app", fallback.executionSide)
        assertEquals(
            listOf("action.post_notification"),
            fallback.actions.filterNot { SystemActionWhitelist.supports(it.typeId) }.map { it.typeId },
        )

        val nonKey = Cmd(
            id = 3, auto = true, ic = Ic.Bolt, title = "前台", desc = "",
            triggers = listOf(CommandItem(4, "前台", "com.example.app", Ic.Bolt, "trigger.app_foreground")),
            actions = listOf(CommandItem(5, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
        )
        assertEquals("app", nonKey.toSystemRuleEntry().executionSide)
    }
}
