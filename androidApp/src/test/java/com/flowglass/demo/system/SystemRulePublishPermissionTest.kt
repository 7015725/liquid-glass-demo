package com.flowglass.demo.system

import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.os.Process
import android.provider.Settings
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.system.trigger.toSystemRuleEntry
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** FG-EV-11：撤权后系统快照必须清退该规则，不能继续让 system_server 执行。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemRulePublishPermissionTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE)
            .edit().clear().commit()
        app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "",
        )
        Shadows.shadowOf(app.getSystemService(AppOpsManager::class.java)).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            app.packageName,
            AppOpsManager.MODE_IGNORED,
        )
        ModuleStatus.clearModern()
        SystemRulePublisher.resetCacheForTest()
    }

    @Test
    fun acceptedOwnershipFollowsTheWrittenSnapshotNotTheLiveProjection() {
        val cmd = Cmd(
            id = 6_701,
            auto = true,
            ic = Ic.Bolt,
            title = "音量上",
            desc = "",
            triggers = listOf(CommandItem(6_702, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
            actions = listOf(CommandItem(6_703, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
            enabled = true,
        )
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(cmd)
        }
        SystemRulePublisher.publish(app, state)
        assertEquals(
            "已接受的系统规则才可被 App 排除",
            setOf(cmd.toSystemRuleEntry().id),
            SystemRulePublisher.acceptedSystemIds(app),
        )
        state.setExecutionSide(cmd.id, "app")
        SystemRulePublisher.publish(app, state)
        assertEquals(emptySet<String>(), SystemRulePublisher.acceptedSystemIds(app))
    }

    @Test
    fun ownershipRequiresTheHookToAcknowledgeTheSnapshotVersion() {
        val cmd = Cmd(
            id = 6_801,
            auto = true,
            ic = Ic.Bolt,
            title = "音量上",
            desc = "",
            triggers = listOf(CommandItem(6_802, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
            actions = listOf(CommandItem(6_803, "振动", "100 毫秒", Ic.Bolt, "action.vibrate")),
            enabled = true,
        )
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(cmd)
        }
        SystemRulePublisher.publish(app, state)
        val raw = app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(SystemRuleSnapshotCodec.KEY_JSON, null)
        val snapshot = requireNotNull(SystemRuleSnapshotCodec.decode(raw.orEmpty()))
        val owned = setOf(cmd.toSystemRuleEntry().id)

        seedAliveHook()
        SystemHookSettings.recordRuntimeStatus(
            context = app,
            rules = 0,
            systemRules = 0,
            version = snapshot.version - 1,
            keyAt = 0,
            keyLabel = "",
            result = "",
        )
        assertEquals(
            "钩子尚未加载该快照时，App 必须继续执行，不能变成双端都不跑",
            emptySet<String>(),
            SystemRulePublisher.acceptedSystemIds(app),
        )

        assertTrue(
            "版本变化才需要重新协调所有权",
            SystemHookSettings.recordRuntimeStatus(
                context = app,
                rules = snapshot.rules.size,
                systemRules = snapshot.rules.size,
                version = snapshot.version,
                keyAt = 0,
                keyLabel = "",
                result = "",
            ),
        )
        assertEquals(
            "钩子确认该版本后，系统侧才拥有该规则",
            owned,
            SystemRulePublisher.acceptedSystemIds(app),
        )
    }

    private fun seedAliveHook() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true)
            .putBoolean("hook_loaded", true)
            .putInt("hook_count", 3)
            .putInt("available_families", 255)
            .putLong("last_heartbeat", System.currentTimeMillis())
            .commit()
    }

    @Test
    fun aSystemRuleMissingItsDndPermissionIsRemovedFromTheSnapshot() {
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(
                Cmd(
                    id = 6_601,
                    auto = true,
                    ic = Ic.Grid,
                    title = "打开应用",
                    desc = "",
                    triggers = listOf(CommandItem(6_602, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
                    conditions = listOf(CommandItem(6_604, "勿扰", "on", Ic.Moon, "condition.dnd_state")),
                    actions = listOf(CommandItem(6_603, "提示", "ok", Ic.Message, "action.toast")),
                    enabled = true,
                ),
            )
        }
        SystemRulePublisher.publish(app, state)
        val raw = app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(SystemRuleSnapshotCodec.KEY_JSON, null)
        val snapshot = SystemRuleSnapshotCodec.decode(raw.orEmpty())
        assertEquals("无权限规则不得进入系统快照", 0, snapshot?.rules?.size ?: -1)
    }
}
