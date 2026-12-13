package com.flowglass.demo.system.log

import android.app.Application
import android.content.Intent
import com.flowglass.demo.system.trigger.SystemHookReceiver
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.demo.xposed.method.MethodHookCaller
import com.flowglass.demo.xposed.method.MethodHookEventVerifier
import com.flowglass.demo.xposed.method.MethodHookHmac
import com.flowglass.demo.xposed.method.MethodHookReplayGuard
import com.flowglass.demo.xposed.method.MethodHookVerification
import com.flowglass.demo.xposed.systemui.SystemUiEventVerifier
import com.flowglass.demo.xposed.systemui.SystemUiPacket
import com.flowglass.demo.xposed.systemui.SystemUiPacketCodec
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
import com.flowglass.demo.xposed.systemui.SystemUiVerification
import com.flowglass.engine.methodhook.MethodExtraction
import com.flowglass.engine.methodhook.MethodExtractionSource
import com.flowglass.engine.methodhook.MethodHookSpec
import com.flowglass.engine.methodhook.MethodHookStatus
import com.flowglass.engine.methodhook.MethodHookVariables
import com.flowglass.engine.methodhook.MethodHookWireEnvelope
import com.flowglass.engine.methodhook.MethodHookWireJson
import com.flowglass.engine.methodhook.MethodHookWirePacket
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.SystemRunReportCodec
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class HookChannelLoggingTest {
    @get:Rule
    val temp = TemporaryFolder()

    @After
    fun tearDown() {
        FlowLog.resetForTest()
    }

    private fun newStore(hookEnabled: Boolean): DiagnosticLogStore {
        val context = RuntimeEnvironment.getApplication()
        val settings = LogSettings(context).apply { hookLogEnabled = hookEnabled }
        return DiagnosticLogStore(
            rootDir = temp.newFolder("hook-logs-${System.nanoTime()}"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
    }

    private fun signedMethodPacket(
        spec: MethodHookSpec,
        token: String,
        type: String,
        seq: Long,
        now: Long,
        variables: Map<String, String> = emptyMap(),
        status: String? = null,
    ): String {
        val body = MethodHookWireJson.encodeEnvelope(
            MethodHookWireEnvelope(
                hookId = spec.id,
                packageName = spec.packageName,
                userId = spec.userId,
                processName = spec.packageName,
                session = "sess-1",
                seq = seq,
                timestamp = now,
                type = type,
                variables = variables,
                status = status,
            ),
        )
        return MethodHookWireJson.encodePacket(
            MethodHookWirePacket(
                hookId = spec.id,
                body = body,
                mac = MethodHookHmac.sign(token, body),
            ),
        )
    }

    private fun signedSystemUiPacket(packet: SystemUiPacket, token: String): String {
        val body = SystemUiPacketCodec.encodeBody(packet)
        return SystemUiPacketCodec.encodeEnvelope(body, MethodHookHmac.sign(token, body))
    }

    @Test
    fun methodHookVerifierLogsRejectedStatusAndRedactedEventsWhenEnabled() {
        val store = newStore(hookEnabled = true)
        FlowLog.install(store)
        try {
            val now = 200_000L
            val spec = MethodHookSpec(
                id = "h1",
                packageName = "com.example.target",
                userId = 0,
                className = "com.example.Target",
                methodName = "run",
                extractions = listOf(
                    MethodExtraction(name = "token", source = MethodExtractionSource.ARGUMENT, argIndex = 0),
                    MethodExtraction(name = "label", source = MethodExtractionSource.ARGUMENT, argIndex = 1),
                ),
            )
            val hmacKey = "hmac_key_" + "001"
            val secretArg = "extracted_val_" + "7788"
            val verifier = MethodHookEventVerifier(
                specFor = { if (it == spec.id) spec else null },
                tokenFor = { if (it == spec.id) hmacKey else null },
                onEvent = { _, _ -> },
                onStatus = { },
                clock = { now },
            )
            val caller = MethodHookCaller(uid = 10123, userId = 0, packages = setOf(spec.packageName))
            val guard = MethodHookReplayGuard { now }

            assertTrue(verifier.verify(caller, "not-json", guard) is MethodHookVerification.Rejected)
            assertTrue(
                verifier.verify(
                    caller,
                    signedMethodPacket(spec, hmacKey, MethodHookWireEnvelope.TYPE_HELLO, 0L, now),
                    guard,
                ) is MethodHookVerification.Accepted,
            )
            assertTrue(
                verifier.verify(
                    caller,
                    signedMethodPacket(
                        spec,
                        hmacKey,
                        MethodHookWireEnvelope.TYPE_INSTALL,
                        1L,
                        now,
                        status = MethodHookStatus.INSTALLED,
                    ),
                    guard,
                ) is MethodHookVerification.Accepted,
            )
            assertTrue(
                verifier.verify(
                    caller,
                    signedMethodPacket(
                        spec,
                        hmacKey,
                        MethodHookWireEnvelope.TYPE_EVENT,
                        2L,
                        now,
                        variables = mapOf(
                            MethodHookVariables.APP to spec.packageName,
                            "token" to secretArg,
                            "label" to "visible-item",
                        ),
                    ),
                    guard,
                ) is MethodHookVerification.Accepted,
            )

            store.flushAll(2_000L)
            val text = store.readChannelTail(DiagnosticChannel.HOOK).lines.joinToString("\n") { it.text }
            assertTrue("被拒绝的方法钩子包应写入 HOOK 通道：$text", text.contains("W/MethodHook: 拒绝包：packet 不是合法 JSON"))
            assertTrue("方法钩子状态变更应写入 HOOK 通道：$text", text.contains("I/MethodHook: 状态变更 hook=h1"))
            assertTrue("方法钩子触发事件应写入 HOOK 通道：$text", text.contains("I/MethodHook: 触发事件 hook=h1"))
            assertTrue("普通提取字段应可见且敏感字段应脱敏：$text", text.contains("label=visible-item") && text.contains("token=***"))
            assertFalse("敏感提取值不得明文落盘：$text", text.contains(secretArg))
        } finally {
            store.close()
        }
    }

    @Test
    fun systemUiVerifierLogsRejectedHelloAndEventsWhenEnabled() {
        val store = newStore(hookEnabled = true)
        FlowLog.install(store)
        try {
            val now = 1_000_000L
            val token = "sysui_key_" + "1234"
            val verifier = SystemUiEventVerifier(
                tokenProvider = { token },
                onHello = { _, _ -> },
                onHeartbeat = { _, _ -> },
                onEvent = { },
                clock = { now },
            )

            assertTrue(verifier.verify("not-json") is SystemUiVerification.Rejected)
            assertTrue(
                verifier.verify(
                    signedSystemUiPacket(
                        SystemUiPacket(
                            type = SystemUiProtocol.TYPE_HELLO,
                            session = "ui-sess-1",
                            seq = 0L,
                            atEpochMs = now,
                            hooks = 3,
                            families = SystemHookFamily.SHADE.mask,
                        ),
                        token,
                    ),
                ) is SystemUiVerification.Accepted,
            )
            assertTrue(
                verifier.verify(
                    signedSystemUiPacket(
                        SystemUiPacket(
                            type = SystemUiProtocol.TYPE_EVENT,
                            session = "ui-sess-1",
                            seq = 1L,
                            atEpochMs = now,
                            kind = SystemUiProtocol.KIND_SHADE,
                            state = "expanded",
                            label = "panel",
                        ),
                        token,
                    ),
                ) is SystemUiVerification.Accepted,
            )

            store.flushAll(2_000L)
            val text = store.readChannelTail(DiagnosticChannel.HOOK).lines.joinToString("\n") { it.text }
            assertTrue("SystemUI 拒绝包应写入 HOOK 通道：$text", text.contains("W/SystemUI: 拒绝包：packet 不是合法 JSON"))
            assertTrue("SystemUI HELLO 应写入 HOOK 通道：$text", text.contains("I/SystemUI: 握手成功 hooks=3"))
            assertTrue("SystemUI 事件应写入 HOOK 通道：$text", text.contains("I/SystemUI: 触发事件 kind=shade state=expanded"))
        } finally {
            store.close()
        }
    }

    @Test
    fun systemUiVerifierDeduplicatesRepeatedIdenticalHelloHandshakesWithinWindow() {
        val store = newStore(hookEnabled = true)
        FlowLog.install(store)
        try {
            var now = 2_000_000L
            val token = "sysui_key_dedupe"
            val verifier = SystemUiEventVerifier(
                tokenProvider = { token },
                onHello = { _, _ -> },
                onHeartbeat = { _, _ -> },
                onEvent = { },
                clock = { now },
            )

            fun sendHello(sessionId: String, hooks: Int) {
                assertTrue(
                    verifier.verify(
                        signedSystemUiPacket(
                            SystemUiPacket(
                                type = SystemUiProtocol.TYPE_HELLO,
                                session = sessionId,
                                seq = 0L,
                                atEpochMs = now,
                                hooks = hooks,
                                families = SystemHookFamily.SHADE.mask,
                            ),
                            token,
                        ),
                    ) is SystemUiVerification.Accepted,
                )
            }

            // 3 identical handshakes within 1 minute -> logged once.
            sendHello("s1", hooks = 3)
            now += 15_000L
            sendHello("s2", hooks = 3)
            now += 15_000L
            sendHello("s3", hooks = 3)

            // Hooks count changes -> logged immediately.
            now += 10_000L
            sendHello("s4", hooks = 4)

            // Same hooks=4 after 6 minutes (> 5 min window) -> logged again.
            now += 6 * 60_000L
            sendHello("s5", hooks = 4)

            store.flushAll(2_000L)
            val helloLines = store.readChannelTail(DiagnosticChannel.HOOK).lines
                .filter { it.text.contains("I/SystemUI: 握手成功") }
            assertTrue("相同握手窗口内应去重，实际=${helloLines.map { it.text }}", helloLines.size == 3)
        } finally {
            store.close()
        }
    }

    @Test
    fun systemHookReceiverLogsLoadedAndRunReportWhenEnabled() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(hookEnabled = true)
        FlowLog.install(store)
        try {
            val receiver = SystemHookReceiver()
            receiver.onReceive(
                context,
                Intent(SystemHookProtocol.ACTION_LOADED)
                    .putExtra(SystemHookProtocol.EXTRA_HOOKS, 5)
                    .putExtra(SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES, SystemHookFamily.KEYS.mask),
            )

            val secret = "sys_tok_" + "5566"
            val reportJson = SystemRunReportCodec.encode(
                SystemRunReport(
                    ruleId = "r-1",
                    ruleName = "音量快捷",
                    status = SystemRunReport.STATUS_SUCCESS,
                    durationMs = 12L,
                    steps = 1,
                    detail = "ok token=$secret",
                    atEpochMs = 1_700_000_000_000L,
                ),
            )
            receiver.onReceive(
                context,
                Intent(SystemHookProtocol.ACTION_RESULT)
                    .putExtra(SystemHookProtocol.EXTRA_RESULT_JSON, reportJson),
            )

            store.flushAll(2_000L)
            val text = store.readChannelTail(DiagnosticChannel.HOOK).lines.joinToString("\n") { it.text }
            assertTrue("SystemHook LOADED 应写入 HOOK 通道：$text", text.contains("I/SystemHook: 模块已加载 hooks=5"))
            assertTrue("SystemHook 执行结果应写入 HOOK 通道：$text", text.contains("I/SystemHook: 系统侧执行结果 rule=音量快捷"))
            assertTrue("系统侧执行详情中的敏感值应脱敏：$text", text.contains("token=***"))
            assertFalse("敏感值不得明文落盘：$text", text.contains(secret))
        } finally {
            store.close()
        }
    }

    @Test
    fun hookChannelSkipsWritesWhenDisabled() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(hookEnabled = false)
        FlowLog.install(store)
        try {
            val methodVerifier = MethodHookEventVerifier(
                specFor = { null },
                tokenFor = { null },
                onEvent = { _, _ -> },
                onStatus = { },
            )
            methodVerifier.verify(
                MethodHookCaller(10123, 0, setOf("com.example.target")),
                "not-json",
                MethodHookReplayGuard(),
            )
            val uiVerifier = SystemUiEventVerifier(
                tokenProvider = { null },
                onHello = { _, _ -> },
                onHeartbeat = { _, _ -> },
                onEvent = { },
            )
            uiVerifier.verify("not-json")
            SystemHookReceiver().onReceive(
                context,
                Intent(SystemHookProtocol.ACTION_LOADED).putExtra(SystemHookProtocol.EXTRA_HOOKS, 2),
            )

            store.flushAll(2_000L)
            assertTrue(store.readChannelTail(DiagnosticChannel.HOOK).lines.isEmpty())
        } finally {
            store.close()
        }
    }
}
