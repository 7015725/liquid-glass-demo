package com.flowglass.demo.system.trigger

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.log.LogFilter
import com.flowglass.demo.system.log.recordDiagnostic
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceStatus
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Synthetic, in-process receiver inputs and a real service/host; no system events are sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ActiveSystemHookReadinessTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val log get() = AppRuntime.of(app).logStore
    private val prefs get() = app.getSharedPreferences("system_hook", Context.MODE_PRIVATE)
    private var service: ServiceController<TriggerService>? = null
    private var now = 1_000_000L
    private var markerId = 0
    private val foreground = SystemHookFamily.FOREGROUND.mask

    @After
    fun cleanup() {
        service?.destroy()
        drainWorker()
        ModuleStatus.clearModern()
        SystemHookSettings.clock = System::currentTimeMillis
    }

    @Test
    fun loadedReplacesFreshZeroCountWithoutWaitingForADifferentHeartbeat() {
        seed(count = 0)
        bindModule()
        startHost(expectFallback = true)
        receive(SystemHookProtocol.ACTION_LOADED, count = 3)
        assertTrue("旧心跳仍新鲜，LOADED 的检测点数已使钩子就绪", SystemHookSettings.isAlive(app))
        assertSource("LOADED 更新检测点数必须让活动宿主改用钩子", fallback = false, starts = 2, stops = 1)
        repeatStableHeartbeats()
        assertSource("LOADED 后相同心跳不能再重装来源", fallback = false, starts = 2, stops = 1)
    }

    @Test
    fun loadedReplacesFreshUnavailableFamilyExactlyOnce() {
        seed(families = SystemHookFamily.PROCESS.mask)
        bindModule()
        startHost(expectFallback = true)
        receive(SystemHookProtocol.ACTION_LOADED)
        receive(SystemHookProtocol.ACTION_LOADED)
        assertTrue("族已覆盖且旧心跳仍新鲜", SystemHookSettings.isAlive(app))
        assertSource("LOADED 族覆盖必须让活动宿主改用钩子一次", fallback = false, starts = 2, stops = 1)
        repeatStableHeartbeats()
        assertSource("相同的族与检测点数不能掩盖转换或重复重装", fallback = false, starts = 2, stops = 1)
    }

    @Test
    fun switchChangesAnAlreadyRunningHostInBothDirections() {
        seed(enabled = false)
        bindModule()
        startHost(expectFallback = true)
        SystemHookSettings.setEnabled(app, true)
        assertSource("启用开关必须使活动宿主改用已就绪钩子", fallback = false, starts = 2, stops = 1)
        SystemHookSettings.setEnabled(app, true)
        repeatStableHeartbeats()
        assertSource("重复启用及稳定心跳不得重装", fallback = false, starts = 2, stops = 1)
        SystemHookSettings.setEnabled(app, false)
        assertSource("关闭开关必须让活动宿主恢复普通兜底", fallback = true, starts = 3, stops = 2)
    }

    @Test
    fun lateModuleBindingAndLossReconcileWithUnchangedFreshHeartbeatFields() {
        seed()
        startHost(expectFallback = true)
        bindModule()
        assertSource("晚到的 API101 首次绑定必须让活动宿主改用钩子", fallback = false, starts = 2, stops = 1)
        bindModule()
        repeatStableHeartbeats()
        assertSource("重复绑定及稳定心跳不得重装", fallback = false, starts = 2, stops = 1)
        ModuleStatus.clearModern()
        assertSource("API101 断开必须恢复兜底", fallback = true, starts = 3, stops = 2)
        ModuleStatus.clearModern()
        assertSource("重复断开不得重装", fallback = true, starts = 3, stops = 2)
    }

    @Test
    fun activeHostStartsWithCurrentLayerAndOnlyReinstallsOnAnEffectiveChange() {
        seed()
        bindModule()
        startHost(expectFallback = false)
        repeatStableHeartbeats()
        receive(SystemHookProtocol.ACTION_HEARTBEAT, count = 4)
        assertSource("仅正数检测点数改变，生效层没变，不得重装", fallback = false, starts = 1, stops = 0)
        receive(SystemHookProtocol.ACTION_HEARTBEAT, count = 0)
        assertSource("失去可用检测点时必须恢复兜底", fallback = true, starts = 2, stops = 1)
        receive(SystemHookProtocol.ACTION_HEARTBEAT, count = 4)
        assertSource("恢复可用检测点时必须改用钩子一次", fallback = false, starts = 3, stops = 2)
    }

    @Test
    fun noActiveHostDoesNotStartServiceForSettingsModuleOrReceiverUpdates() {
        seed(enabled = false, count = 0)
        val idleService = Robolectric.buildService(TriggerService::class.java).create()
        service = idleService // Created, but with no host: must not call ensureHost/start.
        SystemHookSettings.setEnabled(app, true)
        bindModule()
        receive(SystemHookProtocol.ACTION_LOADED)
        repeatStableHeartbeats()
        ModuleStatus.clearModern()
        assertSource("无活动宿主的通知不可以新建宿主", fallback = false, starts = 0, stops = 0)
        assertFalse(TriggerStatus.serviceActive)
    }

    private fun seed(enabled: Boolean = true, count: Int = 3, families: Int = foreground) {
        ModuleStatus.clearModern()
        SystemHookSettings.clock = { now }
        prefs.edit().clear().putBoolean("enabled", enabled).putBoolean("hook_loaded", true)
            .putInt("hook_count", count).putInt("available_families", families)
            .putLong("last_heartbeat", now - 10_000L).commit()
        shadowOf(app).clearStartedServices()
    }

    // These are the production activation/death markers called by ModernModuleStatus's listener.
    private fun bindModule() = ModuleStatus.markModern(101, "Synthetic", "1", 1, listOf("system"))

    private fun startHost(expectFallback: Boolean) {
        // Only the sandbox setting is changed; nothing is enabled on a device.
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(app, FlowAccessibilityService::class.java).flattenToString())
        AppRuntime.of(app).load().apply {
            setEngineRunning(true)
            autoCmds.add(Cmd(
                id = 1L, auto = true, ic = Ic.Bolt, title = "前台合成规则", desc = "",
                triggers = listOf(CommandItem(11L, "应用前台/离开", "切到前台|com.example.synthetic", Ic.Bolt, "trigger.app_foreground")),
                actions = listOf(CommandItem(12L, "提示", "ok", Ic.Message, "action.toast")),
                enabled = true,
            ))
        }
        val controller = Robolectric.buildService(TriggerService::class.java).create()
        service = controller
        controller.get().onStartCommand(Intent(TriggerService.ACTION_START), 0, 1)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (TriggerStatus.registeredSources != 1 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("测试前置：服务确实已启动宿主并注册一条 APP 来源", 1, TriggerStatus.registeredSources)
        assertSource("实际宿主的首次来源安装", fallback = expectFallback, starts = 1, stops = 0)
    }

    private fun receive(action: String, count: Int = 3) {
        SystemHookReceiver().onReceive(app, Intent(action)
            .putExtra(SystemHookProtocol.EXTRA_HOOKS, count)
            .putExtra(SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES, foreground))
    }

    private fun repeatStableHeartbeats() {
        repeat(3) {
            now += 20_000L
            receive(SystemHookProtocol.ACTION_HEARTBEAT)
        }
        assertEquals("稳定心跳应继续刷新持久化时效", now, prefs.getLong("last_heartbeat", -1L))
    }

    private fun drainWorker() {
        val drained = CountDownLatch(1)
        TriggerWorker.scope.launch { drained.countDown() }
        assertTrue("宿主串行队列必须完成这一批处理", drained.await(5, TimeUnit.SECONDS))
    }

    private fun assertSource(message: String, fallback: Boolean, starts: Int, stops: Int) {
        drainWorker()
        val expectedListeners = if (fallback) 1 else 0
        val listenerDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var listeners = ReflectionHelpers.getStaticField<List<*>>(FlowAccessibilityService::class.java, "foregroundListeners")
        // The source switch is posted from the snapshot flow; under a loaded suite it can land
        // after the worker barrier. Wait for the expected listener set, then assert it.
        while (listeners.size != expectedListeners && System.nanoTime() < listenerDeadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
            listeners = ReflectionHelpers.getStaticField(FlowAccessibilityService::class.java, "foregroundListeners")
        }
        assertEquals(message, expectedListeners, listeners.size)
        // The log sink has a FIFO writer; observe a marker queued after the worker barrier before
        // counting the actual start/stop diagnostics (also distinguishes XPOSED -> XPOSED churn).
        val marker = "fg-ev12-fixture-${++markerId}"
        log.recordDiagnostic(TraceKind.SOURCE, TraceStatus.INFO, marker, source = "TEST")
        val filter = LogFilter(kinds = setOf(TraceKind.SOURCE))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var rows = log.query(filter)
        while (rows.none { it.message == marker } && System.nanoTime() < deadline) {
            Thread.sleep(10)
            rows = log.query(filter)
        }
        assertTrue("实际来源日志必须已落笔", rows.any { it.message == marker })
        val appRows = rows.filter { it.source == "APP" }
        assertEquals("$message：来源安装次数", starts, appRows.count { it.status == TraceStatus.STARTED })
        assertEquals("$message：来源卸载次数", stops, appRows.count { it.message == "触发器源已停止" })
        assertNull("就绪通知不可请求再次启动前台服务", shadowOf(app).nextStartedService)
    }
}
