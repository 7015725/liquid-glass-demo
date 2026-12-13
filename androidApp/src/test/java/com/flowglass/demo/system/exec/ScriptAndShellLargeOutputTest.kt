package com.flowglass.demo.system.exec

import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScriptAndShellLargeOutputTest {
    private val root = RootInfo(
        suFound = true,
        granted = true,
        uidLine = "uid=0(root)",
        manager = "KernelSU",
        suPath = "/system/bin/su",
    )

    @Test
    fun rootShellAllowsLargeOutputWithoutFailingAt500Chars() = runBlocking {
        assertTrue("Shell 默认输出上限必须远大于旧的 500 字符", RootTasks.SHELL_OUTPUT_LIMIT >= 65_536)
        val payload = "line-0123456789\n".repeat(1_200).trimEnd() // ~19,200 chars
        val outcome = RootTasks.rootShell(root, "cat big.txt") {
            ProcessResult(0, payload, timedOut = false, truncated = false, stderr = "")
        }
        assertEquals(StepStatus.SUCCESS, outcome.status)
        assertEquals(payload, outcome.outputs["shell.stdout"])
        assertTrue("摘要应展示足够多内容", outcome.detail.length >= 10_000)
    }

    @Test
    fun javaScriptPreservesLargeResultAndExpandedDetail() {
        val item = CommandItem(
            id = 1,
            name = "执行 JavaScript",
            parameter = buildJsonObject {
                put("script", JsonPrimitive("'A'.repeat(20000) + 'END';"))
                put("timeout", JsonPrimitive(10))
            }.toString(),
            ic = Ic.Bolt,
            typeId = "action.script",
        )
        val cmd = Cmd(id = 1, auto = false, ic = Ic.Bolt, title = "大输出测试", desc = "", actions = listOf(item))
        val outcome = ScriptTask.run(RuntimeEnvironment.getApplication(), cmd, item, null)
        assertEquals(StepStatus.SUCCESS, outcome.status)
        val result = outcome.outputs["script.result"] as String
        assertEquals(20_003, result.length)
        assertTrue(result.endsWith("END"))
        assertTrue("JS 步骤摘要应大于旧 900 字符上限", outcome.detail.length > 4_000)
    }

    @Test
    fun javaCodePreservesLargeReturnValueAndExpandedDetail() {
        val item = CommandItem(
            id = 2,
            name = "执行 Java 代码",
            parameter = buildJsonObject {
                put(
                    "code",
                    JsonPrimitive(
                        """
                        StringBuilder sb = new StringBuilder();
                        String chunk = "0123456789".repeat(10);
                        for (int i = 0; i < 200; i++) sb.append(chunk);
                        sb.append("TAIL");
                        return sb.toString();
                        """.trimIndent(),
                    ),
                )
                put("timeout", JsonPrimitive(10))
            }.toString(),
            ic = Ic.Bolt,
            typeId = "action.java_code",
        )
        val cmd = Cmd(id = 2, auto = false, ic = Ic.Bolt, title = "Java大输出", desc = "", actions = listOf(item))
        val outcome = JavaCodeTask.run(RuntimeEnvironment.getApplication(), cmd, item, null)
        assertEquals(StepStatus.SUCCESS, outcome.status)
        val result = outcome.outputs["java.result"] as String
        assertEquals(20_004, result.length)
        assertTrue(result.endsWith("TAIL"))
        assertTrue("Java 步骤摘要应大于旧 900 字符上限", outcome.detail.length > 4_000)
    }
}
