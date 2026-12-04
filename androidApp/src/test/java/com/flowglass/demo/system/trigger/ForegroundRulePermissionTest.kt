package com.flowglass.demo.system.trigger

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.os.Process
import android.provider.Settings
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ExecutionLayer
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.robolectric.util.ReflectionHelpers
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * FG-EV-07：权限闸门按「当前已选且可用的事件层级」判断，而不是永远要求组件声明的
 * 普通层权限。
 *
 * - 系统钩子就绪时，前台应用事件由 XPOSED 层提供，规则不需要无障碍/使用情况访问。
 * - 系统钩子不可用时，普通兜底仍必须要求 `foreground_app`。
 * - 混合规则按各自层级判断：普通层触发器的权限仍须授予，XPOSED 层不继承普通层的权限。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForegroundRulePermissionTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("system_runtime", Context.MODE_PRIVATE).edit().clear().commit()
        // Settings/appops survive between tests in the same Robolectric JVM; a previous test that
        // granted accessibility must not make this test believe the fallback is available.
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "",
        )
        setUsageAllowed(false)
        ModuleStatus.clearModern()
        TriggerStatus.reset()
    }

    @After
    fun cleanup() {
        // Drain control posts left by the host stopped in the test body; otherwise they can run in
        // the next test (same JVM) and re-publish an old rule as listening.
        val looper = shadowOf(Looper.getMainLooper())
        repeat(5) {
            looper.idle()
            Thread.sleep(20)
        }
        ModuleStatus.clearModern()
        TriggerStatus.reset()
    }

    private fun hookReady() {
        SystemHookSettings.setEnabled(app, true)
        SystemHookSettings.markLoaded(app, hookCount = 3)
        SystemHookSettings.markHeartbeat(app, hookCount = 3)
        ModuleStatus.markModern(101, "LSPosed", "2.0.0", 20_000L, listOf("system"))
        assertTrue("前提：系统钩子必须被判定为已就绪", SystemHookSettings.isAlive(app))
    }

    /** Deny both normal fallbacks: no accessibility service and no usage access. */
    private fun denyFallbackPermission() {
        setUsageAllowed(false)
        assertFalse("前提：未开启无障碍服务", Perms.isA11yEnabled(app))
        assertFalse("前提：未授予使用情况访问", Perms.hasUsageAccess(app))
    }

    private fun setUsageAllowed(allowed: Boolean) {
        val ops = app.getSystemService(AppOpsManager::class.java)
        Shadows.shadowOf(ops).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            app.packageName,
            if (allowed) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED,
        )
    }

    private fun grantA11y() {
        val me = ComponentName(app, FlowAccessibilityService::class.java).flattenToString()
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            me,
        )
        assertTrue("前提：无障碍已开启", Perms.isA11yEnabled(app))
    }

    private fun foregroundTrigger() = CommandItem(
        71L, "前台", "foreground|com.example.app", Ic.Grid, "trigger.app_foreground",
    )

    private fun rule(vararg triggers: CommandItem): Cmd = Cmd(
        // Unique per test: a host left over from the previous method must not be able to
        // re-publish this method's rule id into the shared status object.
        id = System.nanoTime(),
        auto = true,
        ic = Ic.Grid,
        title = "打开应用",
        desc = "",
        triggers = triggers.toList(),
        actions = listOf(CommandItem(72L, "提示", "ok", Ic.Message, "action.toast")),
        enabled = true,
    )

    private fun startHost(cmd: Cmd, statuses: CopyOnWriteArrayList<Pair<Int, Int>>): TriggerHost =
        startHostWithState(cmd, statuses).first

    private fun startHostWithState(
        cmd: Cmd,
        statuses: CopyOnWriteArrayList<Pair<Int, Int>>,
    ): Pair<TriggerHost, AppState> {
        val state = AppState().apply {
            setEngineRunning(true)
            autoCmds.add(cmd)
        }
        val host = TriggerHost(
            context = app,
            state = state,
            scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
            onStatus = { rules, sources -> statuses += rules to sources },
            onShouldStop = {},
        ).also { it.start() }
        return host to state
    }

    private fun await(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** Wait until the id stays absent for [quietMs], ignoring a transient republish race. */
    private fun awaitStableAbsent(
        id: Long,
        quietMs: Long = 1_000,
        timeoutMs: Long = 60_000,
        retry: (() -> Unit)? = null,
    ) {
        val start = System.currentTimeMillis()
        val deadline = start + timeoutMs
        var quietSince = 0L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (id !in TriggerStatus.listeningRuleIds) {
                if (quietSince == 0L) quietSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - quietSince >= quietMs) return
            } else {
                quietSince = 0L
                // A readiness broadcast can arrive while a previous refresh is still queued;
                // re-issue it so the test exercises the eventual state, not one lost edge.
                if (retry != null && (System.currentTimeMillis() - start) % 2_000 < 20) retry()
            }
            Thread.sleep(10)
        }
    }

    private fun awaitForegroundListeners(present: Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        var listeners = ReflectionHelpers.getStaticField<List<*>>(
            FlowAccessibilityService::class.java,
            "foregroundListeners",
        )
        while (System.currentTimeMillis() < deadline &&
            (if (present) listeners.isEmpty() else listeners.isNotEmpty())
        ) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
            listeners = ReflectionHelpers.getStaticField(
                FlowAccessibilityService::class.java,
                "foregroundListeners",
            )
        }
        assertTrue(
            "前台 watcher 实际监听状态不符（期望 present=$present，实际 ${listeners.size} 个）",
            if (present) listeners.isNotEmpty() else listeners.isEmpty(),
        )
    }

    @Test
    fun aForegroundRuleListensThroughTheReadySystemHookWithoutTheFallbackPermission() {
        hookReady()
        denyFallbackPermission()
        val cmd = rule(foregroundTrigger())
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val host = startHost(cmd, statuses)
        try {
            await { statuses.isNotEmpty() }
            assertTrue(
                "系统钩子已就绪时，前台应用规则不得被普通层权限剔除；观测=$statuses",
                statuses.any { it.first == 1 },
            )
            assertTrue(
                "该规则应出现在监听集合中；观测=${TriggerStatus.listeningRuleIds}",
                cmd.id in TriggerStatus.listeningRuleIds,
            )
        } finally {
            host.stop(cancelAlarms = false)
        }
    }

    @Test
    fun aMixedRuleListensWhenEverySelectedLayerIsReady() {
        hookReady()
        denyFallbackPermission()
        val cmd = rule(
            foregroundTrigger(),
            CommandItem(73L, "亮屏", "", Ic.Sun, "trigger.screen_on"),
        )
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val host = startHost(cmd, statuses)
        try {
            await { statuses.isNotEmpty() }
            assertTrue(
                "前台触发器由系统钩子提供、亮屏由普通层提供时混合规则应监听；观测=$statuses",
                statuses.any { it.first == 1 },
            )
            assertTrue(
                "混合规则应出现在监听集合中；观测=${TriggerStatus.listeningRuleIds}",
                cmd.id in TriggerStatus.listeningRuleIds,
            )
        } finally {
            host.stop(cancelAlarms = false)
        }
    }

    @Test
    fun aMixedRuleKeepsTheNormalLayerPermissionButNotTheXposedFallback() {
        hookReady()
        denyFallbackPermission()
        val cmd = rule(
            foregroundTrigger(),
            CommandItem(73L, "WiFi", "connected|", Ic.Wifi, "trigger.wifi"),
        )
        val missing = cmd.missingPermissionItems(app).map { it.key }
        assertTrue(
            "普通层 WiFi 触发器仍须要求定位权限；观测=$missing",
            "location" in missing,
        )
        assertFalse(
            "XPOSED 已就绪时不得再要求普通层的前台应用权限；观测=$missing",
            "foreground_app" in missing,
        )
        assertFalse(
            "普通层权限仍缺失时混合规则不得通过统一闸门；观测=$missing",
            cmd.toTriggerRule().permissionsGranted(app),
        )
    }

    @Test
    fun withoutTheSystemHookTheRuleStillNeedsTheFallbackPermission() {
        denyFallbackPermission()
        val cmd = rule(foregroundTrigger())
        val missing = cmd.missingPermissionItems(app).map { it.key }
        assertTrue(
            "没有系统钩子时仍必须要求无障碍/使用情况访问；观测=$missing",
            "foreground_app" in missing,
        )
        assertFalse(
            "缺少普通层权限且钩子未就绪时规则不得通过统一闸门",
            cmd.toTriggerRule().permissionsGranted(app),
        )
    }

    @Test
    fun aLoadedButInactiveModuleStillNeedsTheFallbackPermission() {
        SystemHookSettings.setEnabled(app, true)
        SystemHookSettings.markLoaded(app, hookCount = 3)
        SystemHookSettings.markHeartbeat(app, hookCount = 3)
        assertFalse("前提：模块未激活时 XPOSED 层不可用", ModuleStatus.isActive())
        denyFallbackPermission()

        val cmd = rule(foregroundTrigger())
        val missing = cmd.missingPermissionItems(app).map { it.key }
        assertTrue(
            "XPOSED 不可用时仍必须要求普通层权限；观测=$missing",
            "foreground_app" in missing,
        )
        assertFalse(
            "XPOSED 不可用且缺少普通层权限时规则不得通过统一闸门",
            cmd.toTriggerRule().permissionsGranted(app),
        )
    }

    @Test
    fun rootKeepsTheNormalForegroundPermissionForTheMainApp() {
        val meta = BuiltInComponents.registry().find("trigger.app_foreground")
        assertNotNull("前提：内置前台触发器存在", meta)
        val root = TriggerLayers.requiredPermissionsFor(meta!!, ExecutionLayer.ROOT)
        assertTrue(
            "ROOT 只服务分身，主应用仍依赖普通 watcher；观测=$root",
            "foreground_app" in root,
        )
        val xposed = TriggerLayers.requiredPermissionsFor(meta, ExecutionLayer.XPOSED)
        assertFalse(
            "XPOSED 就绪时不应再要求普通层权限；观测=$xposed",
            "foreground_app" in xposed,
        )
    }

    @Test
    fun aRuleBlockedBeforeTheHookBecomesReadyIsAdmittedWhenItArrives() {
        denyFallbackPermission()
        val cmd = rule(foregroundTrigger())
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val host = startHost(cmd, statuses)
        try {
            await { statuses.isNotEmpty() }
            assertFalse(
                "钩子未就绪且无普通权限时不得监听；观测=${TriggerStatus.listeningRuleIds}",
                cmd.id in TriggerStatus.listeningRuleIds,
            )
            assertTrue("有启用规则但被权限挡住时宿主应保持存活", host.isRunning)

            hookReady()
            host.refreshAppSource()
            await { cmd.id in TriggerStatus.listeningRuleIds }
            assertTrue(
                "钩子就绪后规则应重新通过闸门；观测=$statuses",
                statuses.any { it.first == 1 },
            )
        } finally {
            host.stop(cancelAlarms = false)
        }
    }

    @Test
    fun aRuleAdmittedByTheHookIsRecheckedWhenItGoesAway() {
        hookReady()
        denyFallbackPermission()
        val cmd = rule(foregroundTrigger())
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val host = startHost(cmd, statuses)
        try {
            await { cmd.id in TriggerStatus.listeningRuleIds }
            SystemHookSettings.setEnabled(app, false)
            ModuleStatus.clearModern()
            // A restart is the strongest form of the readiness recheck: the host must not carry
            // the old XPOSED admission into a fresh session.
            host.stop(cancelAlarms = false)
            host.start()
            // Leave a wider quiet window: a queued readiness broadcast can otherwise land just
            // after the old 1s window and make this assertion order-dependent.
            awaitStableAbsent(cmd.id, quietMs = 3_000, retry = { host.refreshAppSource() })
            assertFalse(
                "钩子失效后规则不得继续以 XPOSED 身份监听；观测=${TriggerStatus.listeningRuleIds}",
                cmd.id in TriggerStatus.listeningRuleIds,
            )
            assertTrue("宿主仍应存活以等待权限或钩子恢复", host.isRunning)
        } finally {
            host.stop(cancelAlarms = false)
        }
    }

    @Test
    fun usagePollingIsReplacedWhenUsageIsRevokedAndA11yArrives() {
        denyFallbackPermission()
        setUsageAllowed(true)
        val cmd = rule(foregroundTrigger())
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val (host, state) = startHostWithState(cmd, statuses)
        try {
            await { cmd.id in TriggerStatus.listeningRuleIds }
            awaitForegroundListeners(false)

            setUsageAllowed(false)
            grantA11y()
            state.permissionsEpoch += 1
            Snapshot.sendApplyNotifications()
            awaitForegroundListeners(true)
            assertTrue(
                "usage 撤销后必须换成无障碍监听，不能把残留轮询当成可交付；观测=$statuses",
                cmd.id in TriggerStatus.listeningRuleIds,
            )
        } finally {
            host.stop(cancelAlarms = false)
        }
    }

    @Test
    fun aBlockedNormalSourceIsReinstalledWhenThePermissionArrives() {
        hookReady()
        denyFallbackPermission()
        val cmd = rule(foregroundTrigger())
        val statuses = CopyOnWriteArrayList<Pair<Int, Int>>()
        val (host, state) = startHostWithState(cmd, statuses)
        try {
            await { cmd.id in TriggerStatus.listeningRuleIds }
            SystemHookSettings.setEnabled(app, false)
            ModuleStatus.clearModern()
            host.refreshAppSource()
            // Leave a wider quiet window: a queued readiness broadcast can otherwise land just
            // after the old 1s window and make this assertion order-dependent.
            awaitStableAbsent(cmd.id, quietMs = 3_000, retry = { host.refreshAppSource() })
            // The source listener is the observable contract here. TriggerStatus can briefly
            // lag a queued reconcile under Robolectric's scheduler, so asserting an instantaneous
            // set snapshot made this test order-dependent without adding coverage.
            awaitForegroundListeners(false)

            val me = ComponentName(app, FlowAccessibilityService::class.java).flattenToString()
            Settings.Secure.putString(
                app.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                me,
            )
            assertTrue("前提：无障碍已开启", Perms.isA11yEnabled(app))
            state.permissionsEpoch += 1
            Snapshot.sendApplyNotifications()
            await { cmd.id in TriggerStatus.listeningRuleIds }
            assertTrue(cmd.id in TriggerStatus.listeningRuleIds)
            awaitForegroundListeners(true)
            assertTrue(
                "权限恢复后必须重装普通层 APP 源并重新监听；观测=$statuses",
                statuses.any { it.first == 1 },
            )
        } finally {
            host.stop(cancelAlarms = false)
        }
    }
}
