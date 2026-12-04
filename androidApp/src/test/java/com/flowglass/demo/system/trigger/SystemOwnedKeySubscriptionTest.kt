package com.flowglass.demo.system.trigger

import android.app.Application
import android.content.Context
import android.os.Looper
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemRulePublisher
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * FG-EV-01：系统侧执行的按键规则仍必须由 App 侧声明按键订阅。规则被移交给系统执行，
 * 不等于 App 可以停止观察它；否则按键事件永远不会到达系统运行时。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemOwnedKeySubscriptionTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(SystemRuleSnapshotCodec.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        SystemRulePublisher.resetCacheForTest()
        TriggerStatus.reset()
        SystemHookSettings.setEnabled(app, true)
        val families = SystemHookFamily.entries.fold(0) { mask, family -> mask or family.mask }
        SystemHookSettings.markLoaded(app, hookCount = 3, availableFamilies = families)
        SystemHookSettings.markHeartbeat(app, hookCount = 3, availableFamilies = families)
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

    private fun systemKeyRule(): Cmd = Cmd(
        id = 8_801,
        auto = true,
        ic = Ic.Bolt,
        title = "音量上",
        desc = "",
        triggers = listOf(CommandItem(8_802, "按键", "24 | 关闭", Ic.Bolt, "trigger.key_event")),
        actions = listOf(CommandItem(8_803, "延时", "100 毫秒", Ic.Bolt, "action.delay")),
        enabled = true,
    )

    private fun configKeys(): String? =
        shadowOf(app).broadcastIntents
            .lastOrNull { it.action == SystemHookProtocol.ACTION_CONFIG }
            ?.getStringExtra(SystemHookProtocol.EXTRA_KEYS)

    @Test
    fun aSystemOwnedKeyRuleIsStillSubscribedByTheApp() {
        val cmd = systemKeyRule()
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(cmd)
        }
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val host = TriggerHost(
            context = app,
            state = state,
            scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
            onStatus = { rules, sources -> statuses.add(rules to sources) },
            onShouldStop = {},
        ).also { it.start() }
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline &&
                (configKeys()?.contains("24:") != true || statuses.isEmpty())
            ) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("监听状态必须已完成发布", statuses.isNotEmpty())
            val keys = configKeys().orEmpty()
            assertTrue("系统执行规则仍必须订阅按键 24；实际配置=$keys", keys.contains("24:"))
            assertFalse(
                "移交给系统的规则不得由 App 再执行",
                cmd.id in TriggerStatus.listeningRuleIds,
            )
            assertTrue("只为系统规则保留订阅时宿主不得停止", host.isRunning)
            assertTrue("系统钩子必须已就绪", SystemHookSettings.isAlive(app))
            assertTrue(
                "规则快照必须已获准在系统侧执行",
                cmd.toTriggerRule().id in SystemRulePublisher.acceptedSystemIds(app),
            )
            assertEquals(
                "系统侧规则已订阅，不应误报引擎暂停",
                RuleListenState.LISTENING,
                cmd.listenState(state.running, app),
            )
            assertEquals("监听总数应包含系统侧规则", 1, TriggerStatus.listeningRules)
        } finally {
            host.stop(cancelAlarms = false)
        }
    }


    @Test
    fun anAppRuleWhoseKeyMissedTheBudgetIsNotReportedAsListening() {
        fun appRule(i: Int): Cmd = Cmd(
            id = 9_000L + i,
            auto = true,
            ic = Ic.Bolt,
            title = "app$i",
            desc = "",
            triggers = listOf(
                CommandItem(9_100L + i, "按键", "${1 + i} | 关闭", Ic.Bolt, "trigger.key_event"),
            ),
            // Not in the system whitelist, so these stay app-owned and compete for key slots.
            actions = listOf(CommandItem(9_200L + i, "朗读", "ok", Ic.Message, "action.speak")),
            enabled = true,
        )
        val appRules = (0 until 16).map(::appRule)
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.addAll(appRules)
            autoCmds.add(systemKeyRule())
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
            while (System.currentTimeMillis() < deadline &&
                TriggerStatus.listeningRuleIds.size < 15
            ) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(
                "被挤出的 App 键规则不得显示为监听中；观测=${TriggerStatus.listeningRuleIds}",
                appRules.last().id !in TriggerStatus.listeningRuleIds,
            )
            assertTrue(
                "其余 15 个 App 键规则应继续监听；观测=${TriggerStatus.listeningRuleIds}",
                appRules.dropLast(1).all { it.id in TriggerStatus.listeningRuleIds },
            )
        } finally {
            host.stop(cancelAlarms = false)
        }
    }

    @Test
    fun systemOwnedKeysGetTheLimitedSubscriptionSlotsFirst() {
        fun appRule(i: Int): TriggerRule = TriggerRule(
            id = "app$i",
            cmdId = 10_000L + i,
            name = "app$i",
            enabled = true,
            triggers = listOf(
                TriggerComponent(
                    typeId = TriggerTypes.KEY_EVENT,
                    name = "按键",
                    params = mapOf("keyCode" to JsonPrimitive(1 + i)),
                ),
            ),
        )
        val appRules = (0 until 16).map(::appRule)
        val systemRule = systemKeyRule().toTriggerRule()
        val keys = SystemHookSubscriptions.requiredKeys(appRules + systemRule, setOf(systemRule.id))
            .split(',').filter { it.isNotBlank() }
        assertEquals("按键订阅仍受 16 个上限约束", 16, keys.size)
        assertTrue("系统规则按键必须优先保留；实际=$keys", keys.any { it.startsWith("24:") })
        assertFalse("被挤出的应是普通 App 规则；实际=$keys", keys.any { it.startsWith("16:") })
    }
}
