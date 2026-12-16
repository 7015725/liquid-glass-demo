package com.flowglass.demo.ui

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ParameterCodec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonPrimitive

/**
 * Plain-language text for editor rows. Summaries read the real parameter (loop count, target
 * rule, variable operation) so editing a value is visible without opening the parameter page.
 */
internal object ActionSummary {
    private val registry = BuiltInComponents.registry()

    /** Formatted parameter values, using the same labels as the parameter cards. */
    fun parameterText(item: CommandItem): String {
        if (item.typeId == com.flowglass.engine.FloatingToolCodec.SHOW_TYPE_ID) {
            val (tag, rawConfig) = com.flowglass.demo.system.floatingtool.FloatingToolManager
                .parseShowParams(item.parameter)
            val spec = com.flowglass.engine.FloatingToolCodec.decodeOrDefault(rawConfig)
            return com.flowglass.engine.FloatingToolCodec.summaryText(tag, spec)
        }
        val meta = item.typeId?.let { registry.find(it) } ?: return item.parameter
        val parsed = runCatching { ParameterCodec.parseComponent(meta, item.parameter) }.getOrNull()
            ?: return item.parameter
        return meta.params.mapNotNull { spec ->
            parsed[spec.key]?.let { value ->
                runCatching { ParameterCodec.format(spec, value) }.getOrNull()?.let { withUnit(spec, it) }
            }
        }.filter { it.isNotBlank() }.joinToString(" · ")
    }

    /**
     * Plain integers format without their suffix ("10" instead of "10 秒"), because the shared
     * codec output also feeds text fields where a unit would corrupt edits. Row summaries do want
     * the unit, so it is added here only for integer values that do not already carry it.
     */
    private fun withUnit(spec: com.flowglass.engine.ParamSpec, text: String): String {
        if (spec.type != com.flowglass.engine.ParamType.INTEGER || spec.suffix.isEmpty()) return text
        return if (text.trim().endsWith(spec.suffix)) text else "$text ${spec.suffix}"
    }

    private fun field(item: CommandItem, key: String): String? {
        val meta = item.typeId?.let { registry.find(it) } ?: return null
        val parsed = runCatching { ParameterCodec.parseComponent(meta, item.parameter) }.getOrNull() ?: return null
        val spec = meta.params.firstOrNull { it.key == key } ?: return null
        val value: JsonElement = parsed[key] ?: return null
        return runCatching { ParameterCodec.format(spec, value) }.getOrNull()
    }

    /** A condition in the form used by trigger/condition cards: name plus readable value. */
    fun conditionText(item: CommandItem): String = when (item.typeId) {
        "condition.charging", "condition.screen_state", "condition.dnd_state",
        "condition.keyguard_locked", "condition.airplane_mode", "condition.call_state",
        "condition.flashlight_state", "condition.screen_stay_awake", "condition.sensors_off",
        "condition.vpn_connected", "condition.ime_visible", "condition.notification_panel" ->
            field(item, "state") ?: item.parameter.ifBlank { item.name }
        "condition.mobile_data" -> {
            val stateText = field(item, "state") ?: item.parameter.ifBlank { item.name }
            val slotText = field(item, "slot")
            if (slotText.isNullOrBlank() || slotText == "默认") stateText else "$stateText · $slotText"
        }
        "condition.calendar_day_type" ->
            field(item, "dayType") ?: item.parameter.ifBlank { item.name }
        "condition.always_true" -> "始终满足"
        "condition.charge_type" ->
            field(item, "plug") ?: item.parameter.ifBlank { item.name }
        "condition.screen_orientation" ->
            field(item, "orientation") ?: item.parameter.ifBlank { item.name }
        "condition.ringer_mode" ->
            field(item, "mode") ?: item.parameter.ifBlank { item.name }
        "condition.network_type" ->
            field(item, "network") ?: item.parameter.ifBlank { item.name }
        "condition.battery_range" -> "电量 " + (field(item, "range") ?: item.parameter).ifBlank { "未设置" }
        "condition.js_expression" -> runCatching {
            val script = kotlinx.serialization.json.Json.parseToJsonElement(item.parameter)
                .let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("script")?.jsonPrimitive?.content ?: item.parameter
            "JS 表达式 · ${script.lineSequence().count()} 行"
        }.getOrDefault("JS 表达式")
        "condition.variable" -> {
            val left = field(item, "left")?.takeIf { it.isNotBlank() }
            if (left == null) "请选择变量"
            else listOfNotNull(left, field(item, "op"), field(item, "right")?.takeIf { it.isNotBlank() })
                .joinToString(" ")
        }
        else -> parameterText(item).ifBlank { item.name }
    }

    /** Name plus readable value, without repeating the name when the value already starts with it. */
    fun conditionRowText(item: CommandItem): String {
        val value = conditionText(item)
        val base = if (value.startsWith(item.name)) value else "${item.name}：$value"
        val inverted = if (item.invert) "非 · $base" else base
        return if (!item.enabled) "$inverted（已停用）" else inverted
    }

    fun summarize(item: CommandItem, nested: Int, open: Boolean): String {
        if (!open) return "已折叠 · $nested 项"
        return when (item.typeId) {
            "block.if" -> {
                val condition = item.conditions.firstOrNull()
                    ?: item.branches.firstOrNull()?.conditions?.firstOrNull()
                val head = if (condition == null) "如果（未设置条件）" else "如果 ${conditionText(condition)}"
                if (item.branches.any { it.conditions.isEmpty() }) "$head · 有否则" else head
            }
            "block.loop" -> {
                val mode = item.parameter.substringBefore('|').ifBlank { "按次数" }
                if (mode == "while" || mode == "条件成立时一直循环") "条件成立时重复（最多 1000 次）"
                else {
                    val times = item.parameter.substringAfter('|', "3").toIntOrNull() ?: 3
                    "重复 $times 次 · 内含 ${item.children.size} 步"
                }
            }
            "block.wait_until" -> {
                val condition = item.conditions.firstOrNull()
                val timeout = field(item, "timeout") ?: "30 秒"
                val head = if (condition == null) "等待（未设置条件）" else "等待 ${conditionText(condition)}"
                "$head，最长 $timeout"
            }
            "block.foreach" -> {
                val source = field(item, "source")?.ifBlank { null } ?: "未设置来源"
                "遍历 $source · 内含 ${item.children.size} 步"
            }
            "block.switch" -> {
                val subject = field(item, "subject")?.ifBlank { null } ?: "未设置匹配值"
                "分流 $subject · ${item.branches.size} 个分支"
            }
            "action.delete_var" -> {
                val name = field(item, "name")?.ifBlank { null } ?: "未设置变量"
                val scope = field(item, "scope") ?: "本指令"
                "删除${scope}变量 $name"
            }
            "action.noop" -> "空操作"
            "action.run_rule" -> {
                val target = field(item, "rule")?.ifBlank { null } ?: "未选择指令"
                val wait = field(item, "wait") ?: "等它执行完再继续"
                "执行「$target」· " + if (wait == "等它执行完再继续") "等待完成" else "发起后继续"
            }
            "action.set_var" -> setVarText(item)
            "block.stop" -> {
                val status = field(item, "status") ?: "按成功结束"
                val message = field(item, "message").orEmpty()
                if (message.isBlank()) "停止任务：$status" else "停止任务：$status · $message"
            }
            "block.break" -> "跳出循环"
            "action.toast" -> "提示「" + (field(item, "text") ?: item.parameter) + "」"
            "action.java_code" -> "Java 代码 · " +
                (field(item, "code")?.lineSequence()?.count() ?: 0) + " 行"
            "action.http_request" -> {
                val method = field(item, "method") ?: "GET"
                val url = field(item, "url")?.ifBlank { null } ?: "未设置地址"
                "HTTP 请求 $method $url"
            }
            else -> {
                val value = parameterText(item)
                if (value.isBlank() || value == item.name) item.name else "${item.name} $value"
            }
        }
    }

    /** Direct child preview for a block card; branches count as internal steps too. */
    fun blockPreview(item: CommandItem): String {
        if (item.typeId == "block.wait_until") return "无内部步骤"
        val children = item.children + item.branches.flatMap { it.children }
        if (children.isEmpty()) return "还没有步骤"
        val names = children.map { it.name }.distinct()
        return when {
            children.size == 1 -> names.first()
            children.size == 2 -> names.take(2).joinToString("、")
            else -> names.take(2).joinToString("、") + " 等 ${children.size} 步"
        }
    }

    private fun setVarText(item: CommandItem): String {
        val name = field(item, "name")?.ifBlank { null } ?: "变量"
        val op = field(item, "op") ?: "赋值"
        val value = field(item, "value").orEmpty()
        return when (op) {
            "设为" -> if (value.isBlank()) "$name 设为空" else "$name 设为 $value"
            "加" -> "$name 加 $value".trimEnd()
            "减" -> "$name 减 $value".trimEnd()
            "乘" -> "$name 乘 $value".trimEnd()
            "除" -> "$name 除 $value".trimEnd()
            "赋值" -> if (value.isBlank()) "$name 设为空" else "$name 设为 $value"
            "追加文本" -> "$name 追加 $value".trimEnd()
            else -> "$name $op $value".trimEnd()
        }
    }
}
