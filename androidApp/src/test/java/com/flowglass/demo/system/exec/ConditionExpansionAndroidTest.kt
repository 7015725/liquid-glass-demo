package com.flowglass.demo.system.exec

import android.content.Context
import com.flowglass.demo.system.trigger.SystemEventCache
import com.flowglass.demo.system.trigger.SystemHookSubscriptions
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.PersistedAppState
import com.flowglass.demo.ui.toPersistedAppState
import com.flowglass.demo.ui.toRuleDocument
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.engine.RuleJson
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConditionExpansionAndroidTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        SystemEventCache.clear()
    }

    @Test
    fun systemEventCacheStoresForegroundActivityAudioImeShadeAndQsTile() {
        val now = 1_700_000_000_000L
        SystemEventCache.recordForeground("com.demo.app", 0, now)
        assertEquals("com.demo.app" to 0, SystemEventCache.foregroundApp(now + 1000))

        SystemEventCache.record(
            SystemHookProtocol.EVENT_ACTIVITY_STARTED,
            "com.demo.app",
            0,
            now,
            activityClass = "com.demo.app.DetailActivity",
        )
        assertEquals("com.demo.app" to "com.demo.app.DetailActivity", SystemEventCache.currentActivity(now + 1000))

        SystemEventCache.record(SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED, "com.music.app", 0, now)
        assertEquals(setOf("com.music.app"), SystemEventCache.audioFocusPackages(now + 1000))
        SystemEventCache.record(SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST, "com.music.app", 0, now + 500)
        assertEquals(emptySet<String>(), SystemEventCache.audioFocusPackages(now + 1000))

        SystemEventCache.record(SystemHookProtocol.EVENT_IME_SHOWN, "com.ime.app", 0, now)
        assertEquals(true, SystemEventCache.isImeVisible(now + 1000))
        SystemEventCache.record(SystemHookProtocol.EVENT_IME_HIDDEN, "com.ime.app", 0, now + 500)
        assertEquals(false, SystemEventCache.isImeVisible(now + 1000))

        SystemEventCache.recordSystemUi(SystemHookProtocol.EVENT_UI_SHADE, """{"state":"expanded"}""", now)
        assertEquals(true, SystemEventCache.isNotificationPanelExpanded(now + 1000))

        SystemEventCache.recordSystemUi(SystemHookProtocol.EVENT_UI_QS_TILE, """{"tile":"wifi","state":"active"}""", now)
        assertEquals("active", SystemEventCache.qsTileState("wifi", now + 1000))
        assertNull(SystemEventCache.qsTileState("wifi", now + 400_000))
    }

    @Test
    fun systemHookSubscriptionsAutoSubscribesFamiliesForEnabledConditionsOnly() {
        val rule = TriggerRule(
            id = "r1",
            cmdId = 1L,
            name = "条件订阅",
            enabled = true,
            triggers = listOf(TriggerComponent("trigger.screen_on", "亮屏")),
            conditions = listOf(
                TriggerComponent("condition.foreground_app", "前台", enabled = true),
                TriggerComponent("condition.app_audio_focus", "音频", enabled = true),
                TriggerComponent("condition.notification_panel", "通知栏", enabled = false),
            ),
            nestedConditions = listOf(
                TriggerComponent("condition.qs_tile_state", "磁贴", enabled = true),
            ),
        )
        val mask = SystemHookSubscriptions.requiredFamilies(listOf(rule))
        assertTrue(mask and SystemHookFamily.FOREGROUND.mask != 0)
        assertTrue(mask and SystemHookFamily.AUDIO.mask != 0)
        assertTrue(mask and SystemHookFamily.QS_TILE.mask != 0)
        assertEquals(0, mask and SystemHookFamily.SHADE.mask)
    }

    @Test
    fun scriptTaskEvaluatesBooleanExpressionSafely() {
        val pass = ScriptTask.evaluateBooleanExpression(
            context,
            "Number(get('level')) >= 50 && {flag} === 'ok'",
            timeoutSeconds = 3,
            variables = mapOf("level" to "80", "flag" to "ok"),
        )
        assertTrue(pass.passed)

        val fail = ScriptTask.evaluateBooleanExpression(
            context,
            "Number(get('level')) < 50",
            timeoutSeconds = 3,
            variables = mapOf("level" to "80"),
        )
        assertFalse(fail.passed)

        val syntaxErr = ScriptTask.evaluateBooleanExpression(
            context,
            "function (",
            timeoutSeconds = 3,
            variables = emptyMap(),
        )
        assertFalse(syntaxErr.passed)
        assertTrue(syntaxErr.detail.startsWith("脚本"))
    }

    @Test
    fun counterStoreIncrementsAndResetsAcrossPeriods() {
        val key = "test_rule:42:day"
        assertEquals(1L, ConditionCounterStore.incrementAndRead(context, key, "2026-06-15"))
        assertEquals(2L, ConditionCounterStore.incrementAndRead(context, key, "2026-06-15"))
        assertEquals(1L, ConditionCounterStore.incrementAndRead(context, key, "2026-06-16"))
    }

    @Test
    fun ruleDocumentRoundTripPreservesConditionInvertAndEnabled() {
        val cond = CommandItem(
            id = 10L,
            name = "锁屏状态",
            parameter = "已锁屏",
            ic = Ic.Phone,
            typeId = "condition.keyguard_locked",
            invert = true,
            enabled = false,
        )
        val cmd = Cmd(
            id = 1L,
            auto = true,
            ic = Ic.Bolt,
            title = "测试条件",
            desc = "",
            triggers = listOf(
                CommandItem(id = 2L, name = "亮屏", parameter = "", ic = Ic.Phone, typeId = "trigger.screen_on"),
            ),
            conditions = listOf(cond),
            actions = listOf(
                CommandItem(id = 3L, name = "提示", parameter = "ok", ic = Ic.Message, typeId = "action.toast"),
            ),
        )
        val persisted = PersistedAppState(
            autoCmds = listOf(cmd),
            oneTaps = emptyList(),
            logs = emptyList(),
            running = true,
            mode = 0,
        )
        val doc = persisted.toRuleDocument()
        val encoded = RuleJson.encode(doc)
        val decoded = RuleJson.decode(encoded)
        val restored = decoded.toPersistedAppState()
        val restoredCond = restored.autoCmds.single().conditions.single()
        assertNotNull(restoredCond)
        assertTrue(restoredCond.invert)
        assertFalse(restoredCond.enabled)
        assertEquals("condition.keyguard_locked", restoredCond.typeId)
    }

    @Test
    fun stayAwakeSensorsOffAndSessionScreenOnMinutesReadAndroidState() {
        val provider = AndroidConditionProvider(context)
        android.provider.Settings.Global.putInt(
            context.contentResolver,
            android.provider.Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
            3,
        )
        assertEquals(true, provider.isScreenStayAwake())
        android.provider.Settings.Global.putInt(
            context.contentResolver,
            android.provider.Settings.Global.STAY_ON_WHILE_PLUGGED_IN,
            0,
        )
        assertEquals(false, provider.isScreenStayAwake())

        android.provider.Settings.Global.putInt(context.contentResolver, "sensor_privacy_enabled", 1)
        assertEquals(true, provider.isSensorsOff(com.flowglass.engine.ExecutionLayer.NORMAL))
        android.provider.Settings.Global.putInt(context.contentResolver, "sensor_privacy_enabled", 0)
        assertEquals(false, provider.isSensorsOff(com.flowglass.engine.ExecutionLayer.NORMAL))

        val base = 1_780_272_000_000L
        ScreenOnTimeTracker.resetForTest(context)
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        org.robolectric.Shadows.shadowOf(pm).setIsInteractive(true)
        ScreenOnTimeTracker.onScreenOn(context, base)
        assertEquals(15L, provider.screenOnDurationSinceLastUnlockMinutes(base + 15 * 60_000L))
        org.robolectric.Shadows.shadowOf(pm).setIsInteractive(false)
        assertEquals(0L, provider.screenOnDurationSinceLastUnlockMinutes(base + 20 * 60_000L))
    }

    @Test
    fun p2ServiceRecentTaskAndBluetoothNearbyParsersWorkAccurately() {
        val dumpsysServices = """
            * ServiceRecord{a1b2c3 u0 com.demo.app/.SyncService}
              intent={cmp=com.demo.app/.SyncService}
            * ServiceRecord{d4e5f6 u0 com.other.app/com.other.app.BgService}
        """.trimIndent()
        assertTrue(AndroidConditionProvider.parseRunningServicesContains(dumpsysServices, "com.demo.app", ""))
        assertTrue(AndroidConditionProvider.parseRunningServicesContains(dumpsysServices, "com.demo.app", "SyncService"))
        assertFalse(AndroidConditionProvider.parseRunningServicesContains(dumpsysServices, "com.demo.app", "MissingService"))
        assertFalse(AndroidConditionProvider.parseRunningServicesContains(dumpsysServices, "com.none.app", ""))

        val dumpsysRecents = """
            * Recent #0: Task{12345 #42 type=standard A=10234:com.demo.app U=0 visible=true}
            * Recent #1: Task{67890 #43 type=standard A=9990234:com.clone.app U=999 visible=false}
        """.trimIndent()
        assertTrue(AndroidConditionProvider.parseRecentTasksContains(dumpsysRecents, "com.demo.app", 0))
        assertTrue(AndroidConditionProvider.parseRecentTasksContains(dumpsysRecents, "com.clone.app", 999))
        assertFalse(AndroidConditionProvider.parseRecentTasksContains(dumpsysRecents, "com.clone.app", 10))
        assertFalse(AndroidConditionProvider.parseRecentTasksContains(dumpsysRecents, "com.demo.app.extra", 0))

        assertTrue(BluetoothNearbyScanner.deviceMatches("Pixel Buds Pro", "AA:BB:CC:DD:EE:FF", "Pixel", "", "contains"))
        assertTrue(BluetoothNearbyScanner.deviceMatches("Pixel Buds Pro", "AA:BB:CC:DD:EE:FF", "", "AA:BB:CC:DD:EE:FF", "contains"))
        assertFalse(BluetoothNearbyScanner.deviceMatches("Pixel Buds Pro", "AA:BB:CC:DD:EE:FF", "Sony", "", "contains"))
        assertFalse(BluetoothNearbyScanner.deviceMatches("Pixel Buds Pro", "AA:BB:CC:DD:EE:FF", "Pixel", "11:22:33:44:55:66", "contains"))
    }
}
