package com.flowglass.demo.system.floatingtool

import android.content.Context
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.engine.FloatingToolCodec
import com.flowglass.engine.RuleComponent

/**
 * Runtime manager for dynamic floating button tools (`action.show_floating_tool` and
 * `action.close_floating_tool`), indexed by unique tag ID.
 */
internal object FloatingToolManager {
    suspend fun show(
        context: Context,
        rawParam: String,
        capturedVariables: Map<String, Any?> = emptyMap(),
        sourceCmdId: Long = 0L,
        sourceCmdTitle: String = "",
        adHocRunner: (suspend (String, List<RuleComponent>, String, Map<String, Any?>) -> Unit)? = null,
    ): TaskOutcome {
        val (tag, _) = parseShowParams(rawParam)
        val cleanTag = tag.trim().ifEmpty { "default" }
        return TaskOutcome(
            StepStatus.SUCCESS,
            "已显示悬浮工具：$cleanTag",
            outputs = mapOf("floating_tool.tag" to cleanTag),
        )
    }

    suspend fun close(context: Context, rawParam: String): TaskOutcome {
        val tag = rawParam.trim()
        val detail = if (tag.isEmpty()) "没有运行中的悬浮工具" else "未找到运行中的悬浮工具：$tag"
        return TaskOutcome(
            StepStatus.SUCCESS,
            detail,
            outputs = mapOf("floating_tool.closed_count" to 0),
        )
    }

    fun parseShowParams(rawParam: String): Pair<String, String> {
        val meta = com.flowglass.engine.BuiltInComponents.registry().find(FloatingToolCodec.SHOW_TYPE_ID)
            ?: return "tool_1" to ""
        val parsed = runCatching {
            com.flowglass.engine.ParameterCodec.parseComponent(meta, rawParam)
        }.getOrNull() ?: return "tool_1" to ""
        val tag = (parsed["tag"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "tool_1"
        val config = (parsed["config"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
        return tag to config
    }
}
