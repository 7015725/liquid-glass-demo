package com.flowglass.demo.system.trigger

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemRulePublisher
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * FG-EV-11：只改动作/参数或执行侧时，TriggerRule 不变，snapshotFlow 不能因此不发射；
 * 否则系统侧会一直拿旧规则，直到重启或下一次触发器变化。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemRuleActionEditPublishTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        TriggerStatus.reset()
        SystemHookSettings.setEnabled(app, true)
        SystemHookSettings.markLoaded(app, hookCount = 3)
        SystemRulePublisher.resetCacheForTest()
    }

    @After
    fun cleanup() {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(5) {
            looper.idle()
            Thread.sleep(20)
        }
        TriggerStatus.reset()
    }

    private fun published(): String =
        app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(SystemRuleSnapshotCodec.KEY_JSON, null)
            .orEmpty()

    private fun cmd(delay: String) = Cmd(
        id = 7_701,
        auto = true,
        ic = Ic.Bolt,
        title = "音量上",
        desc = "",
        triggers = listOf(CommandItem(7_702, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
        actions = listOf(CommandItem(7_703, "延时", delay, Ic.Bolt, "action.delay")),
        enabled = true,
    )

    private fun notices(): Int =
        shadowOf(app).broadcastIntents.count { it.action == SystemHookProtocol.ACTION_RULES_UPDATED }

    @Test
    fun anActionOnlyEditRepublishesTheSystemSnapshot() {
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(cmd("100 毫秒"))
        }
        val host = TriggerHost(
            context = app,
            state = state,
            scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
            onStatus = { _, _ -> },
            onShouldStop = {},
        ).also { it.start() }
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline && !published().contains("\"duration\":\"100\"")) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("启动后应发布初始动作；实际=${published()}", published().contains("\"duration\":\"100\""))
            val before = notices()
            state.autoCmds[0] = cmd("200 毫秒")
            Snapshot.sendApplyNotifications()
            val editDeadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < editDeadline && !published().contains("\"duration\":\"200\"")) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(
                "只改动作参数也必须重新发布；实际=${published()}",
                published().contains("\"duration\":\"200\""),
            )
            val noticeDeadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < noticeDeadline && notices() <= before) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("应发出规则更新通知；before=$before after=${notices()}", notices() > before)
        } finally {
            host.stop(cancelAlarms = false)
        }
    }
}
