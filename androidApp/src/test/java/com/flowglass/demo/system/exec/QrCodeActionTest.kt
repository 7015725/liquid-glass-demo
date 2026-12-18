package com.flowglass.demo.system.exec

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class QrCodeActionTest {
    @Test
    fun encodesUtf8ChineseAndLargePayloadUpToVersion40Capacity() {
        val context = RuntimeEnvironment.getApplication()
        // ~1,800 UTF-8 bytes: exceeds medium-EC default when using UTF-8, fits cleanly under L-EC.
        val payload = "流光设备报告=OnePlus-PJE110|".repeat(55)
        assertTrue(payload.toByteArray(Charsets.UTF_8).size in 1_500..2_500)

        val generated = LifeAndNetworkActions.generateQrFile(context, payload, size = 512)
        assertEquals(generated.detail, StepStatus.SUCCESS, generated.status)
        val path = generated.outputs["qr.path"] as String
        assertTrue("生成的二维码文件应存在", File(path).isFile)

        val decoded = LifeAndNetworkActions.decodeQrFile(path)
        assertEquals(decoded.detail, StepStatus.SUCCESS, decoded.status)
        assertEquals(payload, decoded.outputs["qr.text"])
    }

    @Test
    fun oversizedPayloadReturnsFriendlyChineseLimitMessage() {
        val context = RuntimeEnvironment.getApplication()
        val huge = "设备属性=OnePlus_PJE110_14.0.0.817\n".repeat(120) // > 3,500 UTF-8 bytes
        val utf8Bytes = huge.toByteArray(Charsets.UTF_8).size
        assertTrue(utf8Bytes > LifeAndNetworkActions.QR_MAX_UTF8_BYTES)

        val outcome = LifeAndNetworkActions.generateQrFile(context, huge, size = 512)
        assertEquals(StepStatus.FAILURE, outcome.status)
        assertTrue("应给出中文超长提示：${outcome.detail}", outcome.detail.contains("内容过长"))
        assertTrue("应包含当前字节数：${outcome.detail}", outcome.detail.contains(utf8Bytes.toString()))
        assertFalse("不应直接暴露英文原始异常：${outcome.detail}", outcome.detail.contains("Data too big"))
    }

    @Test
    fun imageOverlayUsesWrapContentWithoutDimBehind() {
        val spec = ActionOverlays.imageOverlaySpec()
        assertEquals(android.view.WindowManager.LayoutParams.WRAP_CONTENT, spec.width)
        assertEquals(android.view.WindowManager.LayoutParams.WRAP_CONTENT, spec.height)
        assertEquals(0f, spec.dimAmount, 0.0001f)
        assertFalse(
            "悬浮预览图片窗口不得使用 FLAG_DIM_BEHIND 黑幕遮罩",
            spec.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0,
        )
    }

    @Test
    fun runResultReturnsTheActualTraceIdUsedByTraceEvents() = kotlinx.coroutines.runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val recorded = mutableListOf<com.flowglass.engine.log.TraceEvent>()
        val engine = ExecutionEngine(context) { _, _ -> TaskOutcome(StepStatus.SUCCESS, "ok") }
        engine.traceSink = com.flowglass.engine.log.TraceSink { recorded += it }
        val cmd = com.flowglass.demo.ui.Cmd(
            id = 42L, title = "Trace 关联测试", desc = "", auto = false, enabled = true,
            ic = com.flowglass.demo.ui.Ic.Bolt,
            actions = listOf(com.flowglass.demo.ui.CommandItem(100L, "等待", "1 毫秒", com.flowglass.demo.ui.Ic.Timer, "action.delay")),
        )
        val result = engine.run(cmd, "手动执行", traceId = "trace-explicit-42")
        assertEquals("trace-explicit-42", result.traceId)
        assertTrue(recorded.isNotEmpty())
        assertTrue(recorded.all { it.traceId == result.traceId })
    }
}
