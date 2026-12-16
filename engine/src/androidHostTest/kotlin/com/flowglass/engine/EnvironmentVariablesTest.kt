package com.flowglass.engine

import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerConditions
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EnvironmentVariablesTest {
    private class FakeEnvironment(
        var offset: Int = 0,
        var battery: Int? = 63,
        var charging: Boolean = true,
        var screenOn: Boolean = true,
        var keyguard: Boolean? = false,
        var dnd: Boolean? = true,
        var powerSave: Boolean? = false,
        var dark: Boolean? = true,
        var network: NetworkType = NetworkType.WIFI,
        var ssid: String? = "Home",
        var clipboard: String? = "剪贴板文本",
    ) : TriggerEnvironment {
        override fun zoneOffsetMinutes(atEpochMs: Long): Int = offset
        override fun batteryPercent(): Int? = battery
        override fun isCharging(): Boolean = charging
        override fun isScreenOn(): Boolean = screenOn
        override fun isKeyguardLocked(): Boolean? = keyguard
        override fun isDndOn(): Boolean? = dnd
        override fun powerSaveEnabled(): Boolean? = powerSave
        override fun darkModeEnabled(): Boolean? = dark
        override fun networkType(): NetworkType = network
        override fun wifiSsid(): String? = ssid
        override fun clipboardText(): String? = clipboard
    }

    private class Recorder(
        private val onRun: (Int) -> Unit = {},
    ) : Action {
        val texts = mutableListOf<String>()
        private var runs = 0

        override suspend fun run(context: RunContext, component: RuleComponent): ActionOutcome {
            texts += (component.params["text"] as JsonPrimitive).content
            onRun(runs++)
            return ActionOutcome(StepStatus.SUCCESS, "ok")
        }
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return checkNotNull(result) { "测试协程发生了非同步挂起" }.getOrThrow()
    }

    private fun fake(block: FakeEnvironment.() -> Unit = {}): FakeEnvironment =
        FakeEnvironment().apply(block)

    @Test
    fun catalogContainsTheAgreedSystemEnvironmentNamesAndKeepsBuiltinsSeparate() {
        assertEquals(
            listOf(
                "当前时间", "当前日期", "当前星期", "时间戳",
                "电量", "充电中", "屏幕亮屏", "锁屏", "免打扰", "省电模式", "深色模式",
                "网络类型", "WiFi名称", "剪贴板",
            ),
            EnvironmentVariables.all.map { it.name },
        )
        assertTrue(EnvironmentVariables.all.all { it.scope == VariableScope.ENV })
        assertEquals(listOf("上一步结果"), BuiltInVariables.all.map { it.name })
    }

    @Test
    fun readsLocalDateWeekdayBatteryNetworkAndClipboardValues() {
        val values = EnvironmentVariables.read(1_700_000_000_000L, fake())
        assertEquals("22:13", values["当前时间"])
        assertEquals("2023-11-14", values["当前日期"])
        assertEquals("周二", values["当前星期"])
        assertEquals(1_700_000_000_000L, values["时间戳"])
        assertEquals(63L, values["电量"])
        assertEquals(true, values["充电中"])
        assertEquals(true, values["屏幕亮屏"])
        assertEquals(false, values["锁屏"])
        assertEquals(true, values["免打扰"])
        assertEquals(false, values["省电模式"])
        assertEquals(true, values["深色模式"])
        assertEquals("WiFi", values["网络类型"])
        assertEquals("Home", values["WiFi名称"])
        assertEquals("剪贴板文本", values["剪贴板"])
    }

    @Test
    fun timeAndDateHonourTheEnvironmentZoneOffset() {
        val values = EnvironmentVariables.read(1_700_000_000_000L, fake { offset = 480 })
        assertEquals("06:13", values["当前时间"])
        assertEquals("2023-11-15", values["当前日期"])
        assertEquals("周三", values["当前星期"])
    }

    @Test
    fun unavailableValuesResolveAsEmptyStringsInsteadOfRemainingLiteral() {
        val values = EnvironmentVariables.read(
            1_700_000_000_000L,
            fake {
                battery = null
                keyguard = null
                dnd = null
                powerSave = null
                dark = null
                network = NetworkType.NONE
                ssid = null
                clipboard = null
            },
        )
        assertEquals("", values["电量"])
        assertEquals("", values["锁屏"])
        assertEquals("", values["WiFi名称"])
        assertEquals("", values["剪贴板"])
        assertEquals("无网络", values["网络类型"])
        val template = values.mapKeys { (name, _) -> "env.$name" }
        assertEquals(
            "电量=|剪贴板=|网络=无网络",
            ParamTemplate.expand("电量={env.电量}|剪贴板={env.剪贴板}|网络={env.网络类型}", template),
        )
    }

    @Test
    fun envScopeIsRecognisedOnlyForValidNames() {
        val references = ParamTemplate.references("{env.电量} {env.} {env.a.b} {envX.电量} {{env.电量}}")
        assertEquals(1, references.size)
        assertEquals(VariableReference("env", "电量"), references.single())
        // A bare `{env}` is an ordinary variable name; only the dotted prefix is the env scope.
        assertEquals(
            listOf(VariableReference(null, "env"), VariableReference("env", "电量")),
            ParamTemplate.references("{env} {env.电量}"),
        )
    }

    @Test
    fun envValuesAreLazyAndSnapshotOncePerFlattenedMap() {
        var reads = 0
        val scopes = RunScopes(
            rule = Rule(id = "env-lazy", name = "环境", type = RuleType.MANUAL),
            initial = emptyMap(),
            globals = emptyMap(),
            environmentValues = {
                reads++
                mapOf("电量" to 63L, "剪贴板" to "文本")
            },
        )
        assertTrue(scopes.names().contains("env.电量"))
        assertEquals(0, reads)
        val first = scopes.flattened()
        assertEquals(0, reads)
        assertEquals(63L, first["env.电量"])
        assertEquals(1, reads)
        assertEquals(63L, first["env.电量"])
        assertEquals(1, reads)
        val second = scopes.flattened()
        assertEquals("文本", second["env.剪贴板"])
        assertEquals(2, reads)
    }

    @Test
    fun envValuesAreReadOnlyInSetDeleteAndScriptWrites() {
        val scopes = RunScopes(
            rule = Rule(id = "env-scope", name = "环境", type = RuleType.MANUAL),
            initial = emptyMap(),
            globals = emptyMap(),
            environmentValues = { mapOf("电量" to 63L, "剪贴板" to "文本") },
        )
        assertEquals(63L, scopes.read("env.电量"))
        assertEquals("文本", scopes.read("{env.剪贴板}"))
        assertEquals(63L, scopes.flattened()["env.电量"])
        assertTrue("env.电量" in scopes.names())

        for (call in listOf<() -> Unit>(
            { scopes.setNamed("env.电量", "1", VariableType.INT, "set", VariableScope.LOCAL, false) },
            { scopes.deleteNamed("env.电量", "local") },
            { scopes.writeScript("env.电量", 1L) },
        )) {
            val error = assertFailsWith<IllegalArgumentException> { call() }
            assertTrue(error.message.orEmpty().contains("只读"), error.message)
        }
    }

    @Test
    fun ruleExecutorExpandsEnvLiveBetweenSteps() = runSuspend {
        val environment = fake()
        val recorder = Recorder { runs -> if (runs == 0) environment.battery = 77 }
        val rule = Rule(
            id = "env-exec",
            name = "环境展开",
            type = RuleType.MANUAL,
            enabled = true,
            actions = listOf(
                RuleComponent("action.copy_clipboard", params = mapOf("text" to JsonPrimitive("电量={env.电量}"))),
                RuleComponent("action.copy_clipboard", params = mapOf("text" to JsonPrimitive("电量={env.电量}"))),
            ),
        )
        val log = RuleExecutor(
            registry = BuiltInComponents.registry(),
            actions = mapOf("action.copy_clipboard" to recorder),
            cancellationCheckpoint = CancellationCheckpoint { },
            clock = Clock { 1_700_000_000_000L },
            environment = environment,
        ).run(rule, "测试")

        assertEquals(StepStatus.SUCCESS, log.status, log.detail)
        assertEquals(listOf("电量=63", "电量=77"), recorder.texts)
    }

    @Test
    fun triggerConditionsSeeEnvValues() {
        val environment = fake { battery = 63 }
        val condition = TriggerComponent(
            typeId = "condition.variable",
            name = "变量判断",
            params = mapOf(
                "left" to JsonPrimitive("{env.电量}"),
                "op" to JsonPrimitive("ge"),
                "right" to JsonPrimitive("50"),
            ),
        )
        val outcome = TriggerConditions.evaluate(
            listOf(condition),
            environment,
            1_700_000_000_000L,
            0,
        )
        assertTrue(outcome.passed, outcome.detail)
    }
}
