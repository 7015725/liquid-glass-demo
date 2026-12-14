package com.flowglass.demo.system.log

import android.app.Application
import com.flowglass.demo.system.exec.JavaCodeTask
import com.flowglass.demo.system.exec.ScriptTask
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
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
class ScriptChannelLoggingTest {
    @get:Rule
    val temp = TemporaryFolder()

    @After
    fun tearDown() {
        FlowLog.resetForTest()
    }

    private fun newStore(scriptEnabled: Boolean): DiagnosticLogStore {
        val context = RuntimeEnvironment.getApplication()
        val settings = LogSettings(context).apply { scriptLogEnabled = scriptEnabled }
        return DiagnosticLogStore(
            rootDir = temp.newFolder("script-logs-${System.nanoTime()}"),
            settings = settings,
            clock = { 1_700_000_000_000L },
            zone = TimeZone.getTimeZone("UTC"),
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
    }

    private fun jsItem(script: String): CommandItem = CommandItem(
        id = 1L,
        name = "执行脚本",
        parameter = buildJsonObject {
            put("script", JsonPrimitive(script))
            put("timeout", JsonPrimitive(10))
        }.toString(),
        ic = Ic.Terminal,
        typeId = "action.script",
    )

    private fun javaItem(code: String): CommandItem = CommandItem(
        id = 2L,
        name = "执行 Java 代码",
        parameter = buildJsonObject {
            put("code", JsonPrimitive(code))
            put("timeout", JsonPrimitive(10))
        }.toString(),
        ic = Ic.Terminal,
        typeId = "action.java_code",
    )

    private fun cmd(id: Long, title: String, item: CommandItem): Cmd = Cmd(
        id = id,
        auto = false,
        ic = Ic.Terminal,
        title = title,
        desc = "",
        actions = listOf(item),
    )

    @Test
    fun jsScriptLogsConsoleResultAndRedactsSecretsWhenEnabled() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(scriptEnabled = true)
        FlowLog.install(store)
        try {
            val secret = "js_val_" + "9981"
            val item = jsItem("log('hello-js token=' + '$secret'); 'js-ret-ok';")
            val command = cmd(1L, "JS规则", item)

            val outcome = ScriptTask.run(context, command, item, null)
            assertEquals(outcome.detail, StepStatus.SUCCESS, outcome.status)
            store.flushAll(2_000L)

            val text = store.readChannelTail(DiagnosticChannel.SCRIPT).lines.joinToString("\n") { it.text }
            assertTrue("应包含 JS 日志标签与脱敏内容：$text", text.contains("I/JS: [JS规则] hello-js token=***"))
            assertTrue("应记录 JS 返回结果：$text", text.contains("[JS规则] result") && text.contains("js-ret-ok"))
            assertFalse("敏感值不得明文落盘：$text", text.contains(secret))
        } finally {
            store.close()
        }
    }

    @Test
    fun jsScriptLogsErrorsToScriptChannelWhenEnabled() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(scriptEnabled = true)
        FlowLog.install(store)
        try {
            val secret = "bearer_val_" + "7742"
            val item = jsItem("throw new Error('js-boom Authorization: Bearer ' + '$secret');")
            val command = cmd(2L, "JS错误规则", item)

            val outcome = ScriptTask.run(context, command, item, null)
            assertEquals(StepStatus.FAILURE, outcome.status)
            store.flushAll(2_000L)

            val text = store.readChannelTail(DiagnosticChannel.SCRIPT).lines.joinToString("\n") { it.text }
            assertTrue("应包含 ERROR 级别 JS 日志：$text", text.contains("E/JS: [JS错误规则]"))
            assertTrue("应包含异常消息并脱敏：$text", text.contains("js-boom") && text.contains("Authorization: ***"))
            assertFalse("异常消息中的敏感值不得明文落盘：$text", text.contains(secret))
        } finally {
            store.close()
        }
    }

    @Test
    fun javaScriptLogsHostLogConsoleResultAndErrorsWithRedaction() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(scriptEnabled = true)
        FlowLog.install(store)
        try {
            val pwSecret = "java_pw_" + "3310"
            val errSecret = "java_tok_" + "8821"
            val okItem = javaItem(
                """
                host.log("hello-java password=" + "$pwSecret");
                print("stdout-line");
                error("stderr-line");
                return "java-ret-ok";
                """.trimIndent(),
            )
            val okCmd = cmd(3L, "Java规则", okItem)
            val okOutcome = JavaCodeTask.run(context, okCmd, okItem, null)
            assertEquals(okOutcome.detail, StepStatus.SUCCESS, okOutcome.status)

            val failItem = javaItem("""throw new RuntimeException("java-boom token=" + "$errSecret");""")
            val failCmd = cmd(4L, "Java错误规则", failItem)
            val failOutcome = JavaCodeTask.run(context, failCmd, failItem, null)
            assertEquals(StepStatus.FAILURE, failOutcome.status)

            store.flushAll(2_000L)
            val text = store.readChannelTail(DiagnosticChannel.SCRIPT).lines.joinToString("\n") { it.text }
            assertTrue("应记录 host.log 并脱敏：$text", text.contains("I/Java: [Java规则] hello-java password=***"))
            assertTrue("应记录 stdout/stderr 控制台输出：$text", text.contains("stdout-line") && text.contains("stderr-line"))
            assertTrue("应记录 Java 返回值：$text", text.contains("[Java规则] result") && text.contains("java-ret-ok"))
            assertTrue("应记录 Java 异常：$text", text.contains("E/Java: [Java错误规则]") && text.contains("java-boom token=***"))
            assertFalse("Java host.log 敏感值不得明文落盘：$text", text.contains(pwSecret))
            assertFalse("Java 异常敏感值不得明文落盘：$text", text.contains(errSecret))
        } finally {
            store.close()
        }
    }

    @Test
    fun scriptChannelSkipsWritesWhenDisabled() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(scriptEnabled = false)
        FlowLog.install(store)
        try {
            val js = jsItem("log('hidden-js'); 'ok';")
            val jsCmd = cmd(5L, "JS关闭", js)
            assertEquals(StepStatus.SUCCESS, ScriptTask.run(context, jsCmd, js, null).status)

            val java = javaItem("""host.log("hidden-java"); print("hidden-out"); return "ok";""")
            val javaCmd = cmd(6L, "Java关闭", java)
            assertEquals(StepStatus.SUCCESS, JavaCodeTask.run(context, javaCmd, java, null).status)

            store.flushAll(2_000L)
            assertTrue(store.readChannelTail(DiagnosticChannel.SCRIPT).lines.isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun scriptChannelCapsPerRunConsoleLinesToPreventFlood() {
        val context = RuntimeEnvironment.getApplication()
        val store = newStore(scriptEnabled = true)
        FlowLog.install(store)
        try {
            val item = jsItem("for (var i = 0; i < 100; i++) { log('spam-' + i); } 'capped';")
            val command = cmd(7L, "循环限流", item)
            val outcome = ScriptTask.run(context, command, item, null)
            assertEquals(StepStatus.SUCCESS, outcome.status)
            store.flushAll(2_000L)

            val spamLines = store.readChannelTail(DiagnosticChannel.SCRIPT)
                .lines.count { it.text.contains("spam-") }
            assertEquals("单次脚本 log() 写入 SCRIPT 通道应限制在 64 行以内", 64, spamLines)
        } finally {
            store.close()
        }
    }
}
