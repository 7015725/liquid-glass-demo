package com.flowglass.demo.ui

import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.demo.system.trigger.toSystemRuleEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 执行位置是规则的一部分，必须跟着文档走，而且默认值不能改变旧规则的行为。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExecutionSidePersistenceTest {
    @get:Rule val folder = TemporaryFolder()

    private fun keyRule(side: String, actionType: String = "action.delay") = Cmd(
        id = 7,
        auto = true,
        ic = Ic.Bolt,
        title = "音量上",
        desc = "",
        triggers = listOf(CommandItem(8, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
        actions = listOf(CommandItem(9, "动作", "100 毫秒", Ic.Bolt, actionType)),
        executionSide = side,
    )

    @Test
    fun sideSurvivesTheDocumentRoundTrip() {
        val document = PersistedAppState(
            autoCmds = listOf(keyRule("app")), oneTaps = emptyList(), logs = emptyList(),
            running = true, mode = 1,
        ).toRuleDocument()
        assertEquals("app", document.rules.single().executionSide)

        val restored = document.toPersistedAppState().autoCmds.single()
        assertEquals("app", restored.executionSide)
    }

    @Test
    fun oldDocumentsDefaultToAuto() {
        assertEquals("auto", Cmd(id = 1, auto = true, ic = Ic.Bolt, title = "t", desc = "", actions = emptyList()).executionSide)
    }

    @Test
    fun autoPutsAKeyRuleWithSupportedActionsOnTheSystemSide() {
        assertEquals(
            "system",
            keyRule("auto").toSystemRuleEntry().executionSide,
        )
    }

    @Test
    fun explicitAppKeepsAKeyRuleOnTheAppSide() {
        assertEquals(
            "app",
            keyRule("app").toSystemRuleEntry().executionSide,
        )
    }

    @Test
    fun explicitSystemWithAnAppOnlyActionFallsBackInsteadOfNeverRunning() {
        val entry = keyRule("system", actionType = "action.post_notification").toSystemRuleEntry()
        assertEquals("app", entry.executionSide)
        assertEquals(
            listOf("action.post_notification"),
            entry.actions.filterNot { SystemActionWhitelist.supports(it.typeId) }.map { it.typeId },
        )
    }

    @Test
    fun nonKeyRulesStayOnTheAppEvenWhenAuto() {
        val cmd = Cmd(
            id = 3, auto = true, ic = Ic.Bolt, title = "前台", desc = "",
            triggers = listOf(CommandItem(4, "前台", "com.example.app", Ic.Bolt, "trigger.app_foreground")),
            actions = listOf(CommandItem(5, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
        )
        assertEquals("app", cmd.toSystemRuleEntry().executionSide)
    }
}
