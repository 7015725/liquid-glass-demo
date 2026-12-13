package com.flowglass.demo.system.exec

import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.ScriptVariableAccess
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JavaCodeTaskTest {
    private fun variables(): Pair<ScriptVariableAccess, MutableMap<String, Any?>> {
        val map = linkedMapOf<String, Any?>()
        val access = object : ScriptVariableAccess {
            override fun read(name: String): Any? = map[name]
            override fun write(name: String, value: Any?) { map[name] = value }
            override fun names(): Set<String> = map.keys
        }
        return access to map
    }

    private fun task(code: String, timeout: Int = 30) = CommandItem(
        id = 1,
        name = "执行 Java 代码",
        parameter = buildJsonObject {
            put("code", JsonPrimitive(code))
            put("timeout", JsonPrimitive(timeout))
        }.toString(),
        ic = Ic.Bolt,
        typeId = "action.java_code",
    )

    private fun command(item: CommandItem) = Cmd(
        id = 1,
        auto = false,
        ic = Ic.Bolt,
        title = "Java 测试",
        desc = "",
        actions = listOf(item),
    )

    @Test
    fun returnsTheLastValue() {
        val item = task("return 1 + 2;")
        val result = JavaCodeTask.run(
            RuntimeEnvironment.getApplication(), command(item), item, variables().first,
        )
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("3", result.outputs["java.result"])
    }

    @Test
    fun consoleRetainsOnlyItsByteBudgetDuringWrites() {
        val console = JavaConsoleBuffer(5)
        console.write('a'.code)
        val bytes = "_BCDEFG_".encodeToByteArray()
        console.write(bytes, 1, 4)
        assertEquals(5, console.size())
        console.write(bytes, 0, 0)
        assertFalse("写满但未丢弃内容不应标记截断", console.truncated)
        console.write(bytes, 5, 2)
        assertEquals("批量写入结束前就必须限制保留字节数", 5, console.size())
        assertTrue(console.truncated)
        console.write('!'.code)
        assertEquals("单字节写入也必须受限", 5, console.size())
        assertEquals("aBCDE", console.toString("UTF-8"))
    }

    @Test
    fun ordinaryConsoleOutputKeepsBothStreamsAndTheReturnValue() {
        val item = task("""print("普通输出"); error("诊断信息"); return "完成";""")
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("普通输出\n// Error: 诊断信息\n返回：完成", result.detail)
        assertEquals("完成", result.outputs["java.result"])
    }

    @Test
    fun oversizedConsoleOutputReportsTruncationAndKeepsTheReturnValue() {
        val chunk = "0123456789".repeat(40) // 400 chars
        val item = task("""
            print("开始");
            for (int i = 0; i < 60; i++) { print("$chunk"); }
            for (int i = 0; i < 60; i++) { error("$chunk"); }
            return "完成";
        """.trimIndent())
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("完成", result.outputs["java.result"])
        assertTrue("保留 UTF-8 前缀", result.detail.startsWith("开始\n"))
        assertTrue("执行摘要仍不得超过既有上限", result.detail.length <= InProcessJavaCodeRunner.MAX_DETAIL_CHARS)
        assertTrue("有界摘要内应明确标示控制台输出截断", result.detail.endsWith("控制台输出已截断"))
    }

    @Test
    fun consoleSummaryReservesTheNoticeWithoutSplittingSupplementaryCharacters() {
        val glyph = "🚀"
        val limit = InProcessJavaCodeRunner.MAX_DETAIL_CHARS
        val repeatCount = limit / 2 + 100
        // Below capture byte limit, above MAX_DETAIL_CHARS: adding notice makes cutoff odd.
        val item = task("""print("${glyph.repeat(repeatCount)}"); return "完成";""")
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("完成", result.outputs["java.result"])
        val notice = "\n控制台输出已截断"
        assertTrue(result.detail.endsWith(notice))
        assertTrue("摘要不得超过上限 UTF-16 单元", result.detail.length <= limit)
        val prefix = result.detail.removeSuffix(notice)
        assertTrue("截断提示前不得留半个代理对", Charsets.UTF_8.newEncoder().canEncode(prefix))
        assertEquals(glyph.repeat((limit - notice.length) / 2), prefix)
    }

    @Test
    fun hostLogSummaryDoesNotSplitSupplementaryCharactersAtTheUnmarkedBoundary() {
        val glyph = "🚀"
        val limit = InProcessJavaCodeRunner.MAX_DETAIL_CHARS
        val repeatCount = limit / 2 + 100
        val item = task(
            """
            StringBuilder sb = new StringBuilder("前");
            String chunk = "${glyph.repeat(100)}";
            for (int i = 0; i < ${repeatCount / 100}; i++) sb.append(chunk);
            host.log(sb.toString());
            return "完成";
            """.trimIndent(),
        )
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("完成", result.outputs["java.result"])
        assertTrue("宿主日志摘要不得超过上限 UTF-16 单元", result.detail.length <= limit)
        assertTrue("无提示的摘要也不得留半个代理对", Charsets.UTF_8.newEncoder().canEncode(result.detail))
        assertEquals("前" + glyph.repeat((limit - 1) / 2), result.detail)
    }

    @Test
    fun oversizedUnicodeReturnStaysWithinTheOriginalBudgetAndRemainsValid() {
        val glyph = "🚀"
        val resultLimit = InProcessJavaCodeRunner.MAX_RESULT_CHARS
        val detailLimit = InProcessJavaCodeRunner.MAX_DETAIL_CHARS
        val repeatCount = resultLimit / 2 + 100
        val item = task(
            """
            StringBuilder sb = new StringBuilder("前");
            String chunk = "${glyph.repeat(1_000)}";
            for (int i = 0; i < ${repeatCount / 1_000 + 1}; i++) sb.append(chunk);
            return sb.toString();
            """.trimIndent(),
        )
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        val value = result.outputs["java.result"].toString()
        assertTrue("java.result 不得超过上限 UTF-16 单元", value.length <= resultLimit)
        assertTrue("java.result 截取不得留半个代理对", Charsets.UTF_8.newEncoder().canEncode(value))
        assertEquals("前" + glyph.repeat((resultLimit - 1) / 2), value)
        assertTrue("返回值摘要不得留半个代理对", Charsets.UTF_8.newEncoder().canEncode(result.detail))
        assertTrue(result.detail.length <= detailLimit)
    }

    @Test
    fun parseErrorStripsInlineScriptDumpAndExplainsJava14SyntaxLimit() {
        val item = task(
            """
            // secret-header-comment
            Class<?> c = String.class;
            return c.getName();
            """.trimIndent(),
        )
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertEquals(StepStatus.FAILURE, result.status)
        assertTrue("应包含出错行号：${result.detail}", result.detail.contains("第 2 行"))
        assertTrue("应提示 BeanShell 语法限制：${result.detail}", result.detail.contains("Java 1.4"))
        assertFalse("不应把原始源码片段泄漏到报错摘要：${result.detail}", result.detail.contains("inline evaluation"))
        assertFalse("不应把注释源码泄漏到报错摘要：${result.detail}", result.detail.contains("secret-header-comment"))
    }

    @Test
    fun readsAndWritesTaskVariables() {
        val (access, map) = variables()
        val item = task("""host.setVariable("flag", "on"); return host.getVariable("flag");""")
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, access)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("on", map["flag"])
        assertEquals("on", result.outputs["java.result"])
    }

    @Test
    fun pendingCodeIsNotExecuted() {
        val context = RuntimeEnvironment.getApplication()
        val code = "return 7;"
        JavaCodeGate.markPending(context, code)
        val (access, map) = variables()
        val item = task(code)
        val result = JavaCodeTask.run(context, command(item), item, access)
        assertTrue(result.detail, result.status == StepStatus.FAILURE)
        assertTrue(result.detail, result.detail.contains("待确认"))
        assertTrue(map.isEmpty())
        JavaCodeGate.confirm(context, code)
    }

    @Test
    fun syntaxErrorReportsTheLine() {
        val item = task("int x = ;")
        val result = JavaCodeTask.run(
            RuntimeEnvironment.getApplication(), command(item), item, variables().first,
        )
        assertTrue(result.detail, result.status == StepStatus.FAILURE)
        assertTrue(result.detail, result.detail.contains("第 1 行"))
    }

    @Test
    fun failureDetailDoesNotSplitASupplementaryCharacterAtTheMessageLimit() {
        val prefix = "x".repeat(499)
        val (access, map) = variables()
        val item = task("""
            host.setVariable("flag", "before failure");
            throw new RuntimeException("${prefix}🚀!");
        """.trimIndent())
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, access)
        assertEquals(StepStatus.FAILURE, result.status)
        assertTrue(result.outputs.isEmpty())
        assertEquals("before failure", map["flag"])
        val expected = "Java 代码第 2 行：$prefix"
        assertTrue("异常详情应显示脚本行号及原始消息前缀", result.detail.startsWith(expected))
        assertTrue("500 个 UTF-16 单元的截点不得留下孤立代理项", Charsets.UTF_8.newEncoder().canEncode(result.detail))
        assertEquals(expected, result.detail)
    }

    @Test
    fun failureDetailKeepsASupplementaryCharacterThatFitsAtTheMessageLimit() {
        val prefix = "x".repeat(498) + "🚀"
        val item = task("""throw new RuntimeException("$prefix!");""")
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, null)
        assertEquals(StepStatus.FAILURE, result.status)
        assertEquals("Java 代码第 1 行：$prefix", result.detail)
    }

    @Test(timeout = 10_000)
    fun runawayLoopReportsTimeout() {
        val started = System.nanoTime()
        val item = task("while (true) { host.sleep(50); }", timeout = 1)
        val result = JavaCodeTask.run(
            RuntimeEnvironment.getApplication(), command(item), item, variables().first,
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(result.detail, result.status == StepStatus.FAILURE)
        assertTrue(result.detail, result.detail.contains("超时"))
        assertTrue(result.detail, result.detail.contains("上限 1 秒"))
        assertTrue(result.detail, !result.detail.contains("第 1 行"))
        assertTrue("超时必须在 8 秒内返回，实际 $elapsedMs ms", elapsedMs < 8_000)
    }

    @Test
    fun seesTheAppContextAndAndroidClasses() {
        val item = task("""import android.os.Build; return context.getPackageName() + "/" + Build.MODEL;""")
        val result = JavaCodeTask.run(
            RuntimeEnvironment.getApplication(), command(item), item, variables().first,
        )
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertTrue(result.detail, result.outputs["java.result"].toString().startsWith("com.flowglass.demo/"))
    }

    @Test
    fun secondRunReadsThePreviousWrite() {
        val (access, _) = variables()
        val first = task("""host.setVariable("shared", "v1"); return "ok";""")
        JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(first), first, access)
        val second = task("""return host.getVariable("shared");""")
        val result = JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(second), second, access)
        assertTrue(result.detail, result.status == StepStatus.SUCCESS)
        assertEquals("v1", result.outputs["java.result"])
    }

    @Test
    fun writesAreVisibleAfterTheRun() {
        val (access, map) = variables()
        val item = task("""host.setVariable("count", 5); return "ok";""")
        JavaCodeTask.run(RuntimeEnvironment.getApplication(), command(item), item, access)
        assertEquals(5L, map["count"])
    }
}
