package com.flowglass.demo.system.trigger

import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.HookEventSource
import com.flowglass.demo.xposed.SystemHook
import com.flowglass.engine.Clock
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerDispatcher
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerExecutor
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSkipRecorder
import com.flowglass.engine.trigger.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogAndImeFixesTest {

    private class Android10Imms(
        @Suppress("unused") private val mCurMethodId: String,
    )

    private class Android14BindingController(
        @Suppress("unused") private val mCurId: String,
    )

    private class Android14Imms(
        @Suppress("unused") private val mBindingController: Android14BindingController,
    )

    private class SettingsHolder(private val method: String) {
        @Suppress("unused")
        fun getSelectedInputMethod(): String = method
    }

    private class SettingsBackedImms(
        @Suppress("unused") private val mSettings: SettingsHolder,
    )

    private class OpaqueImms

    @Test
    fun disabledActionPermissionsDoNotBlockTriggerRule() {
        val cmd = Cmd(
            id = 101L,
            auto = true,
            ic = Ic.Bolt,
            title = "边缘手势",
            desc = "",
            enabled = true,
            triggers = listOf(
                CommandItem(
                    id = 1L,
                    name = "边缘手势",
                    parameter = "",
                    ic = Ic.Bolt,
                    typeId = "trigger.edge_gesture",
                    enabled = true,
                ),
            ),
            actions = listOf(
                CommandItem(
                    id = 2L,
                    name = "已停用的无障碍动作",
                    parameter = "",
                    ic = Ic.Bolt,
                    typeId = "action.global_action",
                    enabled = false,
                ),
                CommandItem(
                    id = 3L,
                    name = "弹出悬浮工具",
                    parameter = "",
                    ic = Ic.Bolt,
                    typeId = "action.show_floating_tool",
                    enabled = true,
                ),
            ),
        )

        val rule = cmd.toTriggerRule()
        assertFalse("停用动作的 a11y 权限不得混入规则权限", "a11y" in rule.permissions)
        assertTrue("启用动作的 overlay 权限应保留", "overlay" in rule.permissions)

        val systemEntry = cmd.toSystemRuleEntry()
        assertFalse("停用动作的 a11y 权限不得混入系统侧规则", "a11y" in systemEntry.permissions)

        val ctx = RuntimeEnvironment.getApplication()
        val missingKeys = cmd.missingPermissionItems(ctx).map { it.key }
        assertFalse("停用动作不应出现在缺少权限列表", "a11y" in missingKeys)
    }

    @Test
    fun resolveImeShownCoversLegacyAndAndroid14Hooks() {
        assertEquals(true, SystemHook.resolveImeShown(HookEventSource.IME_SHOW, emptyArray(), true))
        assertEquals(true, SystemHook.resolveImeShown(HookEventSource.IME_SHOW, emptyArray(), null))
        assertNull(SystemHook.resolveImeShown(HookEventSource.IME_SHOW, emptyArray(), false))
        assertEquals(false, SystemHook.resolveImeShown(HookEventSource.IME_HIDE, emptyArray(), null))
        assertEquals(true, SystemHook.resolveImeShown(HookEventSource.IME_STATE, arrayOf(true), null))
        assertEquals(false, SystemHook.resolveImeShown(HookEventSource.IME_STATE, arrayOf(false), null))
        assertEquals(true, SystemHook.resolveImeShown(HookEventSource.IME_VISIBILITY_BITS, arrayOf(0x3, 0), null))
        assertEquals(false, SystemHook.resolveImeShown(HookEventSource.IME_VISIBILITY_BITS, arrayOf(0x1, 0), null))
        assertEquals(false, SystemHook.resolveImeShown(HookEventSource.IME_VISIBILITY_BITS, arrayOf(0x0, 0), null))
    }

    @Test
    fun resolveImePackageCoversAndroid10To14AndFallback() {
        assertEquals(
            "com.sohu.inputmethod.sogou",
            SystemHook.resolveImePackage(Android10Imms("com.sohu.inputmethod.sogou/.SogouIME")),
        )
        assertEquals(
            "com.google.android.inputmethod.latin",
            SystemHook.resolveImePackage(
                Android14Imms(Android14BindingController("com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME")),
            ),
        )
        assertEquals(
            "com.baidu.input",
            SystemHook.resolveImePackage(SettingsBackedImms(SettingsHolder("com.baidu.input/.ImeService"))),
        )
        assertEquals("android", SystemHook.resolveImePackage(OpaqueImms()))
        assertEquals("android", SystemHook.resolveImePackage(null))
    }

    @Test
    fun imeVisibilityWatcherEmitsEventsThatMatchDispatcher() {
        val captured = mutableListOf<Triple<String, TriggerSource, Map<String, String>>>()
        val watcher = ImeVisibilityWatcher { kind, source, data ->
            captured += Triple(kind, source, data)
        }
        watcher.start()
        try {
            assertTrue(watcher.isListening())
            val listenerField = FlowAccessibilityService::class.java.getDeclaredField("imeVisibilityListeners")
            listenerField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val listeners = listenerField.get(null) as Collection<(Boolean, String) -> Unit>
            listeners.forEach { it(true, "com.sohu.inputmethod.sogou") }
            listeners.forEach { it(false, "com.sohu.inputmethod.sogou") }
        } finally {
            watcher.stop()
        }
        assertFalse(watcher.isListening())
        assertEquals(2, captured.size)
        assertEquals(TriggerKinds.IME_VISIBILITY, captured[0].first)
        assertEquals(TriggerSource.A11Y, captured[0].second)
        assertEquals("shown", captured[0].third["ime.state"])
        assertEquals("com.sohu.inputmethod.sogou", captured[0].third["app"])
        assertEquals("hidden", captured[1].third["ime.state"])

        val rule = Cmd(
            id = 102L,
            auto = true,
            ic = Ic.Bolt,
            title = "输入法触发测试",
            desc = "",
            enabled = true,
            triggers = listOf(
                CommandItem(
                    id = 11L,
                    name = "输入法显示/隐藏",
                    parameter = """{"state":"any","package":""}""",
                    ic = Ic.Bolt,
                    typeId = "trigger.ime_visibility",
                    enabled = true,
                ),
            ),
            actions = emptyList(),
        ).toTriggerRule()

        val fired = mutableListOf<String>()
        val dispatcher = TriggerDispatcher(
            clock = Clock { 10_000L },
            environment = object : TriggerEnvironment {
                override fun isCharging(): Boolean = false
                override fun batteryPercent(): Int? = 80
                override fun networkType() = com.flowglass.engine.trigger.NetworkType.NONE
                override fun isScreenOn(): Boolean = true
                override fun zoneOffsetMinutes(atEpochMs: Long): Int = 480
            },
            executor = object : TriggerExecutor {
                override fun isRunning(rule: TriggerRule): Boolean = false
                override fun execute(
                    rule: TriggerRule,
                    binding: TriggerBinding,
                    reason: String,
                    variables: Map<String, Any?>,
                    readOnlyNames: Set<String>,
                ): Boolean {
                    fired += variables["trigger.ime.state"]?.toString()
                        ?: variables["显示状态"]?.toString().orEmpty()
                    return true
                }
            },
            skipRecorder = TriggerSkipRecorder { _, _, _, _ -> },
            debounceMs = 0L,
        )
        captured.forEachIndexed { idx, (kind, source, data) ->
            dispatcher.dispatch(
                TriggerEvent(kind, source, 1_000L + idx * 1_000L, data),
                listOf(rule),
            )
        }
        assertEquals(listOf("shown", "hidden"), fired)
    }

    @Test
    fun imeBaselineTransitionSkipsInitialHidden() {
        assertFalse(SystemHook.shouldEmitImeTransition(previous = null, shown = false))
        assertTrue(SystemHook.shouldEmitImeTransition(previous = null, shown = true))
        assertTrue(SystemHook.shouldEmitImeTransition(previous = false, shown = true))
        assertTrue(SystemHook.shouldEmitImeTransition(previous = true, shown = false))
        assertFalse(SystemHook.shouldEmitImeTransition(previous = true, shown = true))
        assertFalse(SystemHook.shouldEmitImeTransition(previous = false, shown = false))
    }

    @Test
    fun imeAnyStateDebouncesSameEdgeButAllowsQuickOppositeEdge() {
        val rule = Cmd(
            id = 103L,
            auto = true,
            ic = Ic.Bolt,
            title = "输入法任意状态防抖测试",
            desc = "",
            enabled = true,
            triggers = listOf(
                CommandItem(
                    id = 12L,
                    name = "输入法显示/隐藏",
                    parameter = """{"state":"any","package":""}""",
                    ic = Ic.Bolt,
                    typeId = "trigger.ime_visibility",
                    enabled = true,
                ),
            ),
            actions = emptyList(),
        ).toTriggerRule()

        val fired = mutableListOf<String>()
        val dispatcher = TriggerDispatcher(
            clock = Clock { 50_000L },
            environment = object : TriggerEnvironment {
                override fun isCharging(): Boolean = false
                override fun batteryPercent(): Int? = 80
                override fun networkType() = com.flowglass.engine.trigger.NetworkType.NONE
                override fun isScreenOn(): Boolean = true
                override fun zoneOffsetMinutes(atEpochMs: Long): Int = 480
            },
            executor = object : TriggerExecutor {
                override fun isRunning(rule: TriggerRule): Boolean = false
                override fun execute(
                    rule: TriggerRule,
                    binding: TriggerBinding,
                    reason: String,
                    variables: Map<String, Any?>,
                    readOnlyNames: Set<String>,
                ): Boolean {
                    fired += variables["trigger.ime.state"]?.toString()
                        ?: variables["显示状态"]?.toString().orEmpty()
                    return true
                }
            },
            skipRecorder = TriggerSkipRecorder { _, _, _, _ -> },
            debounceMs = 2_000L,
        )
        val pkg = "com.google.android.inputmethod.latin"
        // Show at t=10_000 -> fires
        dispatcher.dispatch(
            TriggerEvent(TriggerKinds.IME_VISIBILITY, TriggerSource.A11Y, 10_000L, mapOf("app" to pkg, "ime.state" to "shown")),
            listOf(rule),
        )
        // Quick hide at t=11_300 (< 2s) -> opposite edge must still fire
        dispatcher.dispatch(
            TriggerEvent(TriggerKinds.IME_VISIBILITY, TriggerSource.A11Y, 11_300L, mapOf("app" to pkg, "ime.state" to "hidden")),
            listOf(rule),
        )
        // Repeated hide at t=11_500 (< 250ms) -> same edge must be debounced
        dispatcher.dispatch(
            TriggerEvent(TriggerKinds.IME_VISIBILITY, TriggerSource.A11Y, 11_500L, mapOf("app" to pkg, "ime.state" to "hidden")),
            listOf(rule),
        )
        // Quick re-show at t=11_900 (< 2s, > 250ms) -> must NOT be swallowed by 2s global debounce
        dispatcher.dispatch(
            TriggerEvent(TriggerKinds.IME_VISIBILITY, TriggerSource.A11Y, 11_900L, mapOf("app" to pkg, "ime.state" to "shown")),
            listOf(rule),
        )
        assertEquals(listOf("shown", "hidden", "shown"), fired)
    }

    @Test
    fun appLogStoreOrdersSameMillisecondEventsNewestInsertedFirst() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = com.flowglass.demo.system.log.AppLogStore(ctx)
        try {
            store.clear()
            val sameMs = 1_797_344_139_221L
            val traceId = "same-ms-trace"
            store.record(
                com.flowglass.engine.log.TraceEvent(
                    traceId = traceId,
                    atEpochMs = sameMs,
                    kind = com.flowglass.engine.log.TraceKind.ACTION,
                    status = com.flowglass.engine.log.TraceStatus.SUCCESS,
                    message = "显示悬浮工具",
                ),
            )
            store.record(
                com.flowglass.engine.log.TraceEvent(
                    traceId = traceId,
                    atEpochMs = sameMs,
                    kind = com.flowglass.engine.log.TraceKind.RUN,
                    status = com.flowglass.engine.log.TraceStatus.SUCCESS,
                    message = "执行结束",
                ),
            )
            assertTrue(store.flush(3_000L))
            val events = store.query(com.flowglass.demo.system.log.LogFilter(limit = 10))
                .filter { it.traceId == traceId }
            assertEquals(2, events.size)
            assertEquals(com.flowglass.engine.log.TraceKind.RUN, events[0].kind)
            assertEquals(com.flowglass.engine.log.TraceKind.ACTION, events[1].kind)
        } finally {
            store.close()
        }
    }
}
