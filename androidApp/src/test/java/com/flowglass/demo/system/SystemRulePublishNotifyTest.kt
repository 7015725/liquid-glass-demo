package com.flowglass.demo.system

import android.content.Context
import com.flowglass.demo.system.trigger.toSystemRuleEntry
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * 编辑规则后系统侧必须立刻看到新规则，否则用户会以为改动没生效。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemRulePublishNotifyTest {
    @org.junit.Before
    fun resetPublisherCache() {
        SystemRulePublisher.resetCacheForTest()
    }


    private fun state(): AppState = AppState().apply {
        autoCmds.add(
            Cmd(
                id = 21, auto = true, ic = Ic.Bolt, title = "音量上", desc = "",
                triggers = listOf(CommandItem(22, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
                actions = listOf(CommandItem(23, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
            ),
        )
    }

    private fun notices(app: android.app.Application) = Shadows.shadowOf(app).broadcastIntents
        .count { it.action == SystemHookProtocol.ACTION_RULES_UPDATED }

    @Test
    fun aChangedRuleSetPingsTheHookExactlyOnce() {
        val app = RuntimeEnvironment.getApplication() as android.app.Application
        val state = state()

        // FlowApp's own startup publish may already have pinged; measure deltas from here.
        val baseline = notices(app)
        SystemRulePublisher.publish(app, state)
        assertEquals(baseline + 1, notices(app))

        // Same payload again: no snapshot write, no ping.
        SystemRulePublisher.publish(app, state)
        assertEquals(baseline + 1, notices(app))

        state.setExecutionSide(21L, "app")
        SystemRulePublisher.publish(app, state)
        assertEquals(baseline + 2, notices(app))
    }

    private class FailingSink : SystemRulePublisher.Sink {
        override fun get(key: String): String? = null
        override fun putAll(values: Map<String, String>): Boolean = false
    }

    @Test
    fun aFailedCommitRetiresInsteadOfLeavingTheOldSnapshotAlive() {
        val app = RuntimeEnvironment.getApplication() as android.app.Application
        val updates = Shadows.shadowOf(app).broadcastIntents
            .count { it.action == SystemHookProtocol.ACTION_RULES_UPDATED }
        val retires = Shadows.shadowOf(app).broadcastIntents
            .count { it.action == SystemHookProtocol.ACTION_RETIRE }

        val published = SystemRulePublisher.publish(app, state(), FailingSink())

        assertEquals(false, published)
        assertEquals(updates, Shadows.shadowOf(app).broadcastIntents
            .count { it.action == SystemHookProtocol.ACTION_RULES_UPDATED })
        assertEquals(retires + 1, Shadows.shadowOf(app).broadcastIntents
            .count { it.action == SystemHookProtocol.ACTION_RETIRE })
    }

    @Test
    fun thePublishedEntryCarriesTheResolvedSide() {
        val app = RuntimeEnvironment.getApplication() as android.app.Application
        SystemRulePublisher.publish(app, state())
        val prefs = app.getSharedPreferences(
            com.flowglass.engine.trigger.SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE,
        )
        val raw = prefs.getString(
            com.flowglass.engine.trigger.SystemRuleSnapshotCodec.KEY_JSON, null,
        )
        val snapshot = com.flowglass.engine.trigger.SystemRuleSnapshotCodec.decode(raw.orEmpty())
        assertEquals("system", snapshot?.rules?.single()?.executionSide)
        assertEquals("system", state().autoCmds.single().toSystemRuleEntry().executionSide)
        val broadcast = Shadows.shadowOf(app).broadcastIntents
            .last { it.action == SystemHookProtocol.ACTION_RULES_UPDATED }
        assertEquals(snapshot?.version, broadcast.getLongExtra(SystemHookProtocol.EXTRA_RULES_VERSION, -1L))
    }
}
