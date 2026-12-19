package com.flowglass.demo.ui

import com.flowglass.demo.system.KeyCodeNames
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.Tier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

enum class CommandSection { TRIGGERS, CONDITIONS, ACTIONS }
data class CommandItem(
    val id: Long,
    val name: String,
    val parameter: String,
    val ic: Ic,
    val typeId: String? = null,
    /** 失败策略：STOP 失败即停 / CONTINUE 继续 / RETRY 重试一次。 */
    val onError: com.flowglass.engine.OnError = com.flowglass.engine.OnError.STOP,
    /** v3：如果的 then、循环的循环体。 */
    val children: List<CommandItem> = emptyList(),
    /** v3：如果的否则如果/否则分支。 */
    val branches: List<CommandBranch> = emptyList(),
    /** v3：如果的分支条件、while 循环条件、wait_until 条件。 */
    val conditions: List<CommandItem> = emptyList(),
    /** C2：折叠状态，只影响编辑页显示。 */
    val collapsed: Boolean = false,
    /** 该组件实例启用的输出绑定；触发器/动作至少一个。 */
    val outputs: List<com.flowglass.engine.OutputBinding> = emptyList(),
    /** 仅条件使用：结果取反（不满足时通过）。 */
    val invert: Boolean = false,
    /** 触发器、条件或动作临时停用时跳过执行。 */
    val enabled: Boolean = true,
    /** 可选步骤备注，用于长流程与结构大纲快速辨识。 */
    val note: String = "",
) {
    val display: String get() {
        val text = when (typeId) {
            "action.post_notification" -> notificationDisplayText(parameter)
            "action.toast" -> toastDisplayText(parameter)
            "action.quick_panel" -> {
                val panelId = com.flowglass.demo.system.quickpanel.QuickPanelStore.extractPanelId(parameter)
                if (panelId.isEmpty()) "" else com.flowglass.demo.system.quickpanel.QuickPanelStore.cachedName(panelId) ?: panelId
            }
            "action.show_floating_tool" -> {
                val (tag, rawConfig) = com.flowglass.demo.system.floatingtool.FloatingToolManager.parseShowParams(parameter)
                val spec = com.flowglass.engine.FloatingToolCodec.decodeOrDefault(rawConfig)
                com.flowglass.engine.FloatingToolCodec.summaryText(tag, spec)
            }
            "action.script" -> runCatching {
                val script = kotlinx.serialization.json.Json.parseToJsonElement(parameter)
                    .let { (it as? kotlinx.serialization.json.JsonObject) }
                    ?.get("script")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    ?: parameter
                "JavaScript · ${script.lineSequence().count()} 行"
            }.getOrDefault("JavaScript")
            "action.java_code" -> runCatching {
                val code = kotlinx.serialization.json.Json.parseToJsonElement(parameter)
                    .let { (it as? kotlinx.serialization.json.JsonObject) }
                    ?.get("code")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    ?: parameter
                "Java · ${code.lineSequence().count()} 行"
            }.getOrDefault("Java")
            "trigger.time", "trigger.time_random", "trigger.time_fixed" ->
                parameter.split('|').filter { it.isNotEmpty() }.joinToString(" · ")
            "trigger.battery_level" -> parameter.split('|').joinToString(" ").trim()
            "trigger.location_enter", "trigger.location_exit" ->
                parameter.split('|').filter { it.isNotEmpty() }.joinToString(" · ")
            "trigger.wifi", "trigger.bluetooth", "trigger.notification",
            "trigger.app_foreground", "trigger.app_foreground_any", "trigger.app_process",
            "trigger.app_crash", "trigger.activity", "trigger.task_removed", "trigger.keyguard",
            "trigger.window_focus", "trigger.audio_focus", "trigger.ime_visibility",
            "trigger.screen_node", "trigger.logcat", "trigger.edge_gesture",
            "trigger.screen_gesture", "trigger.corner_swipe", "trigger.back_nav",
            "trigger.qs_tile", "trigger.menu_action", "trigger.browser_url",
            "trigger.shortcut", "trigger.back_nav_start", "trigger.back_nav_done",
            "trigger.dynamic_shortcut", "trigger.browser_intercept",
            "trigger.media", "trigger.foreground_service", "trigger.headset", "trigger.app_method_call" ->
                parameter.split('|').filter { it.isNotEmpty() }.joinToString(" · ")
            "trigger.intent_received" -> parameter.split('|').drop(1).filter { it.isNotEmpty() }
                .joinToString(" · ")
            "trigger.http_request" -> parameter.split('|').drop(1).filter { it.isNotEmpty() }
                .joinToString(" · ")
            "trigger.share_received", "trigger.sms_received", "trigger.notification_removed",
            "trigger.notification_updated", "trigger.media_track" ->
                parameter.split('|').filter { it.isNotEmpty() }.joinToString(" · ")
            "trigger.battery_temperature", "trigger.usb_device", "trigger.screen_rotation",
            "trigger.broadcast" ->
                parameter.split('|').filter { it.isNotEmpty() }.joinToString(" · ")
            "trigger.key_event", "trigger.key_advanced", "trigger.key_combine" -> keySummary(parameter)
            "condition.app_process_state" -> parameter.split('|').joinToString(" · ")
            "condition.js_expression" -> runCatching {
                val script = kotlinx.serialization.json.Json.parseToJsonElement(parameter)
                    .let { (it as? kotlinx.serialization.json.JsonObject) }
                    ?.get("script")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    ?: parameter
                "JavaScript · ${script.lineSequence().count()} 行"
            }.getOrDefault("JavaScript")
            "condition.battery_range" -> parameter
            "condition.variable" -> ActionSummary.conditionText(this)
            else -> if (typeId?.startsWith("condition.") == true) ActionSummary.conditionText(this) else parameter
        }.let { compact ->
            val skipStructured = typeId in setOf(
                "action.script", "action.java_code", "action.post_notification",
                "action.toast", "condition.js_expression",
            )
            if (typeId != null && !skipStructured && parameter.trimStart().startsWith("{")) {
                structuredDisplay(typeId, parameter) ?: compact
            } else compact
        }
        return if (text.isEmpty()) name else "$name：$text"
    }
    override fun toString() = display
}

data class CommandBranch(
    val children: List<CommandItem> = emptyList(),
    val conditions: List<CommandItem> = emptyList(),
    val caseValue: String = "",
)

/** Depth-first walk: the node itself first, then conditions, body and branches. */
fun List<CommandItem>.allItems(): List<CommandItem> = flatMap { item ->
    listOf(item) + item.conditions.allItems() + item.children.allItems() +
        item.branches.flatMap { branch -> branch.conditions.allItems() + branch.children.allItems() }
}

fun List<CommandItem>.findItem(id: Long): CommandItem? =
    firstOrNull { it.id == id } ?: firstNotNullOfOrNull { item ->
        item.conditions.findItem(id) ?: item.children.findItem(id)
            ?: item.branches.firstNotNullOfOrNull { it.conditions.findItem(id) ?: it.children.findItem(id) }
    }

fun List<CommandItem>.updateItem(id: Long, change: (CommandItem) -> CommandItem): List<CommandItem> = map { item ->
    if (item.id == id) change(item) else item.copy(
        conditions = item.conditions.updateItem(id, change),
        children = item.children.updateItem(id, change),
        branches = item.branches.map { branch ->
            branch.copy(
                conditions = branch.conditions.updateItem(id, change),
                children = branch.children.updateItem(id, change),
            )
        },
    )
}

fun List<CommandItem>.removeItem(id: Long): List<CommandItem> =
    filterNot { it.id == id }.map { item ->
        item.copy(
            conditions = item.conditions.removeItem(id),
            children = item.children.removeItem(id),
            branches = item.branches.map { branch ->
                branch.copy(conditions = branch.conditions.removeItem(id), children = branch.children.removeItem(id))
            },
        )
    }

/** Moves an item inside whichever sibling list contains it. */
fun List<CommandItem>.moveItem(id: Long, delta: Int): List<CommandItem> {
    val from = indexOfFirst { it.id == id }
    if (from >= 0) {
        val to = from + delta
        return if (to !in indices) this else toMutableList().apply { add(to, removeAt(from)) }
    }
    return map { item ->
        item.copy(
            conditions = item.conditions.moveItem(id, delta),
            children = item.children.moveItem(id, delta),
            branches = item.branches.map { branch ->
                branch.copy(conditions = branch.conditions.moveItem(id, delta), children = branch.children.moveItem(id, delta))
            },
        )
    }
}

/** Moves among siblings only; used when a drag preview is committed once. */
fun List<CommandItem>.moveItemTo(id: Long, newIndex: Int): List<CommandItem> {
    val from = indexOfFirst { it.id == id }
    if (from < 0 || isEmpty()) return this
    val to = newIndex.coerceIn(0, lastIndex)
    if (to == from) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

internal fun parameterSummaryMaxLines(typeId: String?): Int =
    if (typeId == "action.post_notification") 2 else 1

/**
 * The notification parameter stores `title|content` for compatibility. User-facing rows must
 * never show that separator: an empty title shows only the content; a non-empty title uses the
 * `标题 · 内容` form. A body may contain further separators and is kept intact.
 */
internal fun notificationDisplayText(parameter: String): String {
    val structured = structuredOrNull(parameter, "content")
    if (structured != null) {
        val title = structured["title"]?.jsonPrimitive?.content.orEmpty()
        val content = structured["content"]?.jsonPrimitive?.content.orEmpty()
        return when {
            title.isEmpty() -> content
            content.isEmpty() -> title
            else -> "$title · $content"
        }
    }
    val split = parameter.indexOf('|')
    if (split < 0) return parameter
    val title = parameter.substring(0, split)
    val content = parameter.substring(split + 1)
    return when {
        title.isEmpty() -> content
        content.isEmpty() -> title
        else -> "$title · $content"
    }
}

internal fun toastDisplayText(parameter: String): String =
    structuredOrNull(parameter, "text")?.get("text")?.jsonPrimitive?.content ?: parameter

private fun structuredOrNull(parameter: String, key: String): JsonObject? {
    if (!parameter.trimStart().startsWith("{")) return null
    return runCatching { Json.parseToJsonElement(parameter) as? JsonObject }
        .getOrNull()?.takeIf { it[key] is JsonPrimitive }
}

/** Structured parameters are used when a field contains the legacy `|` separator. */
private fun structuredDisplay(typeId: String, parameter: String): String? {
    val meta = runCatching {
        com.flowglass.engine.BuiltInComponents.registry().find(typeId)
    }.getOrNull() ?: return null
    val parsed = runCatching {
        com.flowglass.engine.ParameterCodec.parseComponent(meta, parameter)
    }.getOrNull() ?: return null
    return meta.params.mapNotNull { spec ->
        parsed[spec.key]?.let { value ->
            runCatching { com.flowglass.engine.ParameterCodec.format(spec, value) }.getOrNull()
        }
    }.filter { it.isNotBlank() }.joinToString(" · ")
}
data class CommandOption(
    val name: String,
    val ic: Ic,
    val defaultParameter: String,
    val category: Int = 0,
    val typeId: String? = null,
    val categoryName: String = "设备",
    /** Presentation badge only; availability must use [supports], never this ordinal. */
    val minTier: com.flowglass.engine.Tier = com.flowglass.engine.Tier.NORMAL,
    /** Layers declared by [com.flowglass.engine.ComponentMeta]; picker availability uses these. */
    val supports: List<com.flowglass.engine.LayerSupport> = emptyList(),
    /** Present in the catalog for discoverability but not selectable in this stage. */
    val comingSoon: Boolean = false,
    /** Metadata description, or the parameter labels when it has none. */
    val detail: String = "",
    val permissions: List<String> = emptyList(),
    /** Bilingual & acronym search keywords (e.g. "wifi", "bt", "qr", "tts", "js"). */
    val searchAliases: String = "",
)
fun Cmd.items(section: CommandSection): List<CommandItem> = when (section) {
    CommandSection.TRIGGERS -> triggers
    CommandSection.CONDITIONS -> conditions
    CommandSection.ACTIONS -> actions
}

/** Badge copy for a component's minimum privilege tier. */
internal val Tier.badgeLabel: String
    get() = when (this) {
        Tier.NORMAL -> ""
        Tier.SHIZUKU -> "需 Shizuku"
        Tier.ROOT -> "需 Root"
        Tier.XPOSED -> "需 LSPosed"
    }

/**
 * The add panel is driven entirely by [com.flowglass.engine.BuiltInComponents]: the list,
 * the categories and the tier badges come from each [ComponentMeta]. A component merged in
 * another branch therefore shows up here without touching this file. Icons are cosmetic:
 * a new typeId falls back to its metadata category, then to its kind.
 */
object CommandCatalog {
    private val registry = com.flowglass.engine.BuiltInComponents.registry()

    /** Precise icons for the ids this build knows; unknown ids fall back to the category. */
    private fun icon(typeId: String): Ic? = when (typeId) {
        "trigger.time", "condition.time_range", "condition.weekday", "condition.calendar_day_type", "condition.screen_on_duration" -> Ic.Clock
        "trigger.location_enter", "trigger.location_exit" -> Ic.Location
        "trigger.notification_received", "trigger.notification", "action.post_notification",
        "condition.app_has_notification", "condition.notification_panel" -> Ic.Bell
        "trigger.battery_low", "trigger.battery_level", "condition.battery_range",
        "condition.charging", "condition.charge_type",
        "trigger.power_connected", "trigger.power_disconnected" -> Ic.Battery
        "trigger.screen_on", "trigger.screen_off", "trigger.user_present", "trigger.boot_completed",
        "condition.screen_state", "condition.keyguard_locked", "condition.screen_orientation",
        "condition.screen_stay_awake", "condition.call_state" -> Ic.Phone
        "trigger.charging", "action.wifi_switch", "trigger.wifi", "trigger.wifi_changed",
        "condition.network_type", "condition.wifi_connected", "condition.wifi_signal" -> Ic.Wifi
        "trigger.bluetooth_connected", "trigger.bluetooth", "trigger.headset", "action.bluetooth_switch",
        "condition.bluetooth_connected", "condition.bluetooth_nearby", "condition.headset_connected" -> Ic.Bluetooth
        "trigger.http_request" -> Ic.Link
        "trigger.intent_received", "trigger.share_received" -> Ic.Share
        "trigger.quick_setting" -> Ic.Tap
        "trigger.key_event", "trigger.key_advanced", "trigger.key_combine" -> Ic.Tap
        "trigger.call_state", "trigger.missed_call" -> Ic.Phone
        "trigger.sms_received" -> Ic.Message
        "trigger.notification_removed" -> Ic.Bell
        "trigger.media_track" -> Ic.Play
        "trigger.calendar_changed" -> Ic.Clock
        "trigger.application_started", "trigger.app_foreground", "trigger.app_foreground_any",
        "trigger.activity", "trigger.task_removed", "trigger.window_focus",
        "action.launch_app", "action.force_stop", "trigger.app_method_call",
        "condition.foreground_app", "condition.current_activity",
        "condition.app_process_state", "condition.service_running",
        "condition.app_has_task", "condition.app_window_focus" -> Ic.Grid
        "trigger.audio_focus", "condition.app_audio_focus" -> Ic.Play
        "trigger.ime_visibility", "trigger.screen_node",
        "condition.ime_visible", "condition.screen_node_exists",
        "condition.screen_node_text", "condition.screen_color_match",
        "condition.screen_image_exists", "condition.screen_region_stable",
        "condition.screen_text_ocr" -> Ic.Search
        "trigger.logcat", "condition.js_expression" -> Ic.Terminal
        "trigger.edge_gesture", "trigger.screen_gesture", "trigger.corner_swipe",
        "trigger.back_nav", "trigger.qs_tile", "trigger.menu_action",
        "trigger.back_nav_start", "trigger.back_nav_done",
        "condition.qs_tile_state" -> Ic.Tap
        "trigger.browser_url", "trigger.browser_intercept", "condition.vpn_connected" -> Ic.Globe
        "trigger.shortcut", "trigger.dynamic_shortcut" -> Ic.Grid
        "condition.dnd_state", "action.dnd_switch", "action.ringer_mode",
        "condition.ringer_mode" -> Ic.Moon
        "action.set_brightness", "action.set_volume", "condition.available_memory" -> Ic.Gauge
        "action.copy_clipboard" -> Ic.Copy
        "action.input_text" -> Ic.Edit
        "action.delay", "condition.trigger_count", "condition.rule_enabled" -> Ic.Timer
        "action.root_shell" -> Ic.Terminal
        "action.http_request" -> Ic.Link
        "action.open_url" -> Ic.Globe
        "action.vibrate", "action.flashlight", "condition.flashlight_state",
        "condition.sensors_off", "condition.always_true" -> Ic.Bolt
        "action.media_control" -> Ic.Play
        "action.speak", "action.toast" -> Ic.Message
        "action.screen_timeout", "action.auto_rotate" -> Ic.Phone
        "action.global_action" -> Ic.Tap
        "action.airplane_mode", "condition.airplane_mode" -> Ic.Plane
        "action.mobile_data", "condition.mobile_data", "action.sim_network" -> Ic.Signal
        // Phase 1-4 new actions & blocks
        "action.auto_brightness" -> Ic.Sun
        "action.dark_mode" -> Ic.Moon
        "action.location_switch", "action.get_location", "action.map_navigate" -> Ic.Location
        "action.nfc_switch", "action.hotspot_switch", "action.wifi_connect" -> Ic.Wifi
        "action.master_sync" -> Ic.Refresh
        "action.screen_power", "action.stay_awake", "action.screen_rotation",
        "action.get_screen_on_time" -> Ic.Phone
        "action.adjust_volume", "action.play_ringtone", "action.audio_focus",
        "action.audio_record", "action.speech_to_text" -> Ic.Bell
        "action.sensors_off", "action.biometric_verify" -> Ic.Shield
        "action.start_activity", "action.app_state", "action.service_control",
        "action.switch_last_app", "action.get_app_info" -> Ic.Grid
        "action.expand_panel", "action.remove_notification", "action.click_notification" -> Ic.Bell
        "action.read_clipboard" -> Ic.Copy
        "action.regex_match", "action.regex_replace", "action.text_process" -> Ic.Edit
        "action.set_rule_enabled" -> Ic.Bolt
        "action.stop_all_runs" -> Ic.Stop
        "action.tap", "action.swipe", "action.inject_key", "action.click_node",
        "action.scroll_page" -> Ic.Tap
        "action.read_node_text", "action.find_color", "action.find_image",
        "action.ocr_screen", "action.click_ocr_text", "action.qr_code" -> Ic.Search
        "action.text_edit_action" -> Ic.Edit
        "action.wait_ui_idle" -> Ic.Timer
        "action.take_screenshot", "action.display_image", "action.set_wallpaper" -> Ic.Image
        "action.show_dialog", "action.show_danmu", "action.send_sms" -> Ic.Message
        "action.quick_panel" -> Ic.Grid
        "action.show_floating_tool" -> Ic.Layers
        "action.close_floating_tool" -> Ic.Close
        "action.screen_flash" -> Ic.Sun
        "action.download_file" -> Ic.ArrowDown
        "action.share_content" -> Ic.Share
        "action.delete_var" -> Ic.Trash
        "block.foreach" -> Ic.Refresh
        "block.switch" -> Ic.Layers
        "action.noop" -> Ic.More
        else -> null
    }

    /** Category icons keep new components legible without a per-id entry. */
    internal fun categoryIcon(category: String, kind: ComponentKind? = null): Ic = when (category) {
        "定时" -> Ic.Clock
        "通知" -> Ic.Bell
        "位置" -> Ic.Location
        "网络" -> Ic.Wifi
        "应用" -> Ic.Grid
        "屏幕" -> Ic.Search
        "脚本" -> Ic.Terminal
        "文本" -> Ic.Copy
        "流程控制" -> Ic.Timer
        "设备" -> Ic.Phone
        "按键" -> Ic.Tap
        "系统" -> Ic.Settings
        else -> when (kind) {
            ComponentKind.TRIGGER -> Ic.Bolt
            ComponentKind.CONDITION -> Ic.Shield
            ComponentKind.ACTION -> Ic.Play
            null -> Ic.Puzzle
        }
    }

    fun meta(typeId: String): ComponentMeta? = registry.find(typeId)

    /** Categories in registry order: 定时, 设备, 位置, 通知, 网络, 应用 ... */
    fun categories(section: CommandSection): List<String> = options(section).map { it.categoryName }.distinct()

    /**
     * Legacy sidecar buckets (`Cmd.category`, persisted as 0..6). Only used to classify
     * rules whose trigger id is missing from the current registry.
     */
    private val legacyBuckets = mapOf("定时" to 2, "通知" to 3, "位置" to 4, "设备" to 5, "网络" to 6, "应用" to 5)

    internal fun legacyBucket(category: String): Int = legacyBuckets[category] ?: 0

    /** Reverse of [legacyBuckets] for rules saved before triggers carried type ids. */
    internal fun legacyCategoryName(bucket: Int): String? = when (bucket) {
        2 -> "定时"
        3 -> "通知"
        4 -> "位置"
        5 -> "设备"
        6 -> "网络"
        else -> null
    }

    /** Superseded type ids stay readable in old rules but are not offered as new triggers. */
    private val hiddenFromCatalog = setOf("trigger.battery_low", "trigger.charging")

    private val optionsByKind = registry.all().groupBy { it.kind }
        .mapValues { (_, metas) -> metas.map { meta ->
            val default = com.flowglass.engine.ParameterCodec.formatComponent(meta,
                meta.params.associate { it.key to it.defaultValue })
            CommandOption(
                name = meta.name,
                ic = icon(meta.typeId) ?: categoryIcon(meta.category, meta.kind),
                defaultParameter = default,
                category = legacyBucket(meta.category),
                typeId = meta.typeId,
                categoryName = meta.category,
                minTier = meta.minTier,
                supports = meta.supports,
                comingSoon = meta.comingSoon,
                detail = meta.description.ifBlank { meta.params.joinToString(" · ") { it.label } },
                permissions = meta.permissions,
                searchAliases = aliasesFor(meta.typeId),
            )
        } }

    /** Common English/acronym/synonym aliases for instant component search. */
    internal fun aliasesFor(typeId: String): String = when (typeId) {
        "action.wifi_switch", "action.wifi_connect", "trigger.wifi", "trigger.wifi_changed",
        "condition.wifi_connected", "condition.wifi_signal" -> "wifi wlan 无线 局域网"
        "action.bluetooth_switch", "trigger.bluetooth", "trigger.bluetooth_connected",
        "condition.bluetooth_connected", "condition.bluetooth_nearby" -> "bt bluetooth ble 蓝牙 耳机 附近 扫描"
        "condition.service_running" -> "service running background 服务 运行 后台"
        "condition.app_has_task" -> "task recent app 任务 最近任务 多任务"
        "action.qr_code" -> "qr qrcode barcode 二维码 扫码 识别 生成"
        "action.speak" -> "tts speech voice 朗读 语音 播报"
        "action.root_shell" -> "shell sh bash cmd su root 命令行 终端 脚本"
        "action.script", "condition.js_expression" -> "js javascript script 代码 脚本 表达式"
        "action.java_code" -> "java code beanshell 代码 脚本"
        "action.http_request", "trigger.http_request" -> "http https api webhook curl post get 请求 接口 网络"
        "action.regex_match", "action.regex_replace" -> "regex regexp 正则 匹配 替换 提取"
        "action.text_process" -> "text string split trim replace json 文本 处理 截取 拼接"
        "action.send_sms", "trigger.sms_received" -> "sms message 短信 验证码 信息"
        "action.nfc_switch" -> "nfc 近场 刷卡"
        "action.biometric_verify" -> "biometric fingerprint face auth 指纹 面容 人脸 生物识别 验证 鉴权"
        "action.copy_clipboard", "action.read_clipboard" -> "clipboard copy paste 剪贴板 复制 读取 粘贴"
        "action.tap" -> "tap click touch coordinate 点击 触摸 坐标 屏幕"
        "action.swipe" -> "swipe drag scroll gesture 滑动 拖拽 手势"
        "action.click_node", "action.read_node_text", "trigger.screen_node",
        "condition.screen_node_exists", "condition.screen_node_text" -> "node view ui a11y accessibility 节点 控件 元素 无障碍 查找 文本"
        "action.scroll_page" -> "scroll list page 滚动 翻页 列表"
        "action.take_screenshot" -> "screenshot capture snap 截图 截屏 屏幕"
        "action.find_color", "condition.screen_color_match" -> "color pixel rgb hex 找色 取色 颜色 像素"
        "action.find_image", "condition.screen_image_exists" -> "image template match zncc 找图 识图 模板 图像 匹配"
        "condition.screen_region_stable" -> "stable static diff screen 静止 画面 变化 区域 稳定"
        "action.ocr_screen", "action.click_ocr_text", "condition.screen_text_ocr" -> "ocr text recognize screen click 识字 文字 识别 屏幕 点击"
        "action.speech_to_text" -> "speech voice asr stt mic 语音 转文字 识别 麦克风 离线"
        "action.toast" -> "toast tip 提示 吐司 弹窗"
        "action.show_dialog" -> "dialog alert confirm input prompt 对话框 弹窗 输入 确认 选择"
        "action.show_danmu" -> "danmu barrage overlay 弹幕 悬浮 滚动 字幕"
        "action.quick_panel" -> "quick panel grid drawer menu 快捷面板 悬浮面板 宫格 九宫格 快捷菜单"
        "action.show_floating_tool" -> "floating tool button overlay widget drag tap longpress 悬浮工具 悬浮按钮 浮窗 拖动 单击 长按"
        "action.close_floating_tool" -> "close floating tool dismiss overlay tag 关闭悬浮工具 关闭悬浮按钮 隐藏浮窗 标签"
        "action.post_notification", "trigger.notification", "trigger.notification_received",
        "action.remove_notification", "action.click_notification" -> "notification notify push 通知 推送 状态栏 清除"
        "action.set_volume", "action.adjust_volume" -> "volume audio sound mute 音量 声音 静音 媒体"
        "action.set_brightness", "action.auto_brightness" -> "brightness light screen 亮度 屏幕 自动亮度"
        "action.dark_mode" -> "dark night theme 深色 暗黑 夜间 模式"
        "action.hotspot_switch" -> "hotspot tether ap 热点 共享"
        "action.location_switch", "action.get_location", "action.map_navigate",
        "trigger.location_enter", "trigger.location_exit" -> "gps location map geo 定位 位置 导航 地理围栏"
        "action.dnd_switch", "condition.dnd_state" -> "dnd do not disturb 勿扰 静音"
        "action.airplane_mode", "condition.airplane_mode" -> "airplane flight 飞行模式"
        "action.mobile_data", "action.sim_network", "condition.mobile_data" -> "mobile data 4g 5g sim 流量 移动数据"
        "action.flashlight", "condition.flashlight_state" -> "flash torch light 手电筒 闪光灯"
        "condition.screen_stay_awake" -> "stay awake screen 常亮 保持唤醒"
        "action.sensors_off", "condition.sensors_off" -> "sensor privacy camera mic 传感器 隐私 关闭"
        "condition.calendar_day_type" -> "calendar workday weekend date 日历 工作日 周末 月初 月末 单双日"
        "condition.always_true" -> "true always 恒为真 无条件 占位"
        "action.vibrate" -> "vibrate haptic 震动 振动"
        "action.delay" -> "delay sleep wait timer 延迟 等待 延时 倒计时"
        "action.launch_app", "action.start_activity", "action.force_stop", "action.app_state" -> "app activity package launch kill stop 启动 打开 应用 页面 强行停止"
        "action.set_wallpaper" -> "wallpaper background 壁纸 桌面 锁屏"
        "action.audio_record" -> "record mic audio 录音 麦克风"
        "action.download_file" -> "download file url 下载 文件"
        "action.share_content" -> "share send 分享 发送"
        "action.play_ringtone" -> "ringtone alarm sound 铃声 提示音 播放"
        "action.open_url" -> "url link browser web 网页 链接 浏览器"
        "block.if" -> "if else branch condition 如果 判断 分支"
        "block.loop" -> "loop while for repeat 循环 重复"
        "block.foreach" -> "foreach iterate list array 遍历 列表 循环"
        "block.switch" -> "switch case match 分支 匹配 选择"
        "action.set_var", "action.delete_var", "condition.variable" -> "var variable set delete 变量 赋值 删除"
        "action.run_rule", "action.set_rule_enabled" -> "rule call sub 规则 指令 调用 启用 开关"
        "trigger.time", "trigger.time_fixed", "trigger.time_random", "condition.time_range" -> "time clock schedule cron 定时 时间 闹钟"
        "trigger.battery_level", "condition.battery_range", "condition.charging" -> "battery power charge 电量 电池 充电"
        "trigger.quick_setting" -> "qs tile quick setting 快捷磁贴 下拉 控制中心"
        "trigger.edge_gesture", "trigger.screen_gesture", "trigger.corner_swipe" -> "gesture swipe edge 手势 边缘 侧滑"
        else -> ""
    }

    fun options(section: CommandSection): List<CommandOption> = when (section) {
        CommandSection.TRIGGERS -> optionsByKind[ComponentKind.TRIGGER].orEmpty()
            .filterNot { it.typeId in hiddenFromCatalog }
        CommandSection.CONDITIONS -> optionsByKind[ComponentKind.CONDITION].orEmpty()
        CommandSection.ACTIONS -> optionsByKind[ComponentKind.ACTION].orEmpty()
    }
}


/** Moves [id] into the children of its previous sibling when that sibling can host steps. */
fun List<CommandItem>.moveIntoPreviousBlock(id: Long, canHost: (CommandItem) -> Boolean): List<CommandItem> {
    val i = indexOfFirst { it.id == id }
    if (i >= 0) {
        if (i == 0 || !canHost(this[i - 1])) return this
        val item = this[i]
        val host = this[i - 1]
        return toMutableList().apply {
            set(i - 1, host.copy(children = host.children + item))
            removeAt(i)
        }
    }
    return map { item ->
        item.copy(
            conditions = item.conditions.moveIntoPreviousBlock(id, canHost),
            children = item.children.moveIntoPreviousBlock(id, canHost),
            branches = item.branches.map { branch ->
                branch.copy(
                    conditions = branch.conditions.moveIntoPreviousBlock(id, canHost),
                    children = branch.children.moveIntoPreviousBlock(id, canHost),
                )
            },
        )
    }
}

/** Moves [id] out of the block that owns it, placing it right after that block. */
fun List<CommandItem>.moveOutOfBlock(id: Long): List<CommandItem> {
    if (any { it.id == id }) return this
    for (index in indices) {
        val host = this[index]
        if (host.children.any { it.id == id }) {
            val child = host.children.first { it.id == id }
            return toMutableList().apply {
                set(index, host.copy(children = host.children.filterNot { it.id == id }))
                add(index + 1, child)
            }
        }
    }
    return map { item ->
        item.copy(
            conditions = item.conditions.moveOutOfBlock(id),
            children = item.children.moveOutOfBlock(id),
            branches = item.branches.map { branch ->
                branch.copy(
                    conditions = branch.conditions.moveOutOfBlock(id),
                    children = branch.children.moveOutOfBlock(id),
                )
            },
        )
    }
}

/** True when [id] has a previous sibling that accepts child steps. */
fun List<CommandItem>.canMoveIntoPreviousBlock(id: Long, canHost: (CommandItem) -> Boolean): Boolean {
    val i = indexOfFirst { it.id == id }
    if (i >= 0) return i > 0 && canHost(this[i - 1])
    return any { item ->
        item.conditions.canMoveIntoPreviousBlock(id, canHost) ||
            item.children.canMoveIntoPreviousBlock(id, canHost) ||
            item.branches.any { it.conditions.canMoveIntoPreviousBlock(id, canHost) || it.children.canMoveIntoPreviousBlock(id, canHost) }
    }
}

/** Registry-backed container check shared by the editor and the move-target panel. */
fun CommandItem.canHostSteps(): Boolean {
    val block = typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it)?.block }
    return block == com.flowglass.engine.BlockKind.IF ||
        block == com.flowglass.engine.BlockKind.LOOP ||
        block == com.flowglass.engine.BlockKind.FOREACH ||
        block == com.flowglass.engine.BlockKind.SWITCH
}

/** Walks only steps and their bodies/branches; conditions are not movable steps. */
fun List<CommandItem>.actionNodes(): List<CommandItem> = flatMap { item ->
    listOf(item) + item.children.actionNodes() +
        item.branches.flatMap { branch -> branch.children.actionNodes() }
}

fun List<CommandItem>.findActionNode(id: Long): CommandItem? =
    firstOrNull { it.id == id } ?: firstNotNullOfOrNull { item ->
        item.children.findActionNode(id)
            ?: item.branches.firstNotNullOfOrNull { it.children.findActionNode(id) }
    }

private fun CommandItem.containsActionNode(id: Long): Boolean =
    children.any { it.id == id || it.containsActionNode(id) } ||
        branches.any { branch -> branch.children.any { it.id == id || it.containsActionNode(id) } }

internal fun List<CommandItem>.actionChildrenOf(parentId: Long?, branch: Int?): List<CommandItem>? {
    if (parentId == null) return if (branch == null) this else null
    val parent = findActionNode(parentId) ?: return null
    if (!parent.canHostSteps()) return null
    if (branch == null) return parent.children
    return parent.branches.getOrNull(branch)?.children
}

/**
 * Moves a step between any two action lists. [targetParentId] null means the root list;
 * a non-null branch selects an else-if/else body, otherwise the block body is used.
 *
 * [targetIndex] is the final index in the destination after the source is removed. Empty
 * destination lists accept only index 0. Invalid targets return null without changing the tree.
 */
fun List<CommandItem>.moveActionTo(
    sourceId: Long,
    targetParentId: Long?,
    targetBranch: Int?,
    targetIndex: Int,
    canHost: (CommandItem) -> Boolean = { it.canHostSteps() },
): List<CommandItem>? {
    val source = findActionNode(sourceId) ?: return null
    if (sourceId == targetParentId) return null
    if (targetParentId == null) {
        if (targetBranch != null) return null
    } else {
        val parent = findActionNode(targetParentId) ?: return null
        if (!canHost(parent)) return null
        if (targetBranch != null && targetBranch !in parent.branches.indices) return null
    }
    if (targetParentId != null && source.containsActionNode(targetParentId)) return null

    val targetList = actionChildrenOf(targetParentId, targetBranch) ?: return null
    val sourceInTarget = targetList.any { it.id == sourceId }
    val maxIndex = if (sourceInTarget) targetList.lastIndex else targetList.size
    if (targetIndex !in 0..maxIndex) return null

    val removed = removeItem(sourceId)
    val insertAt = targetIndex.coerceIn(0, actionChildrenOf(targetParentId, targetBranch)?.size ?: 0)
    return when {
        targetParentId == null -> removed.toMutableList().apply { add(insertAt, source) }
        targetBranch == null -> removed.updateItem(targetParentId) { parent ->
            val children = parent.children.toMutableList().apply { add(insertAt, source) }
            parent.copy(children = children)
        }
        else -> removed.updateItem(targetParentId) { parent ->
            parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                if (index != targetBranch) branch else {
                    val children = branch.children.toMutableList().apply { add(insertAt, source) }
                    branch.copy(children = children)
                }
            })
        }
    }
}

/**
 * Moves a batch of sibling action steps into [targetParentId]/[targetBranch] at [targetIndex],
 * preserving their relative order. [targetIndex] is interpreted against the target list AFTER
 * removing the moving items.
 */
fun List<CommandItem>.moveActionsTo(
    sourceIds: List<Long>,
    targetParentId: Long?,
    targetBranch: Int?,
    targetIndex: Int,
    canHost: (CommandItem) -> Boolean = { it.canHostSteps() },
): List<CommandItem>? {
    val idSet = sourceIds.toSet()
    if (idSet.isEmpty()) return null
    val sources = actionNodes().filter { it.id in idSet }
    if (sources.size != idSet.size) return null
    if (targetParentId != null) {
        if (targetParentId in idSet) return null
        val parent = findActionNode(targetParentId) ?: return null
        if (!canHost(parent)) return null
        if (targetBranch != null && targetBranch !in parent.branches.indices) return null
        if (sources.any { it.containsActionNode(targetParentId) }) return null
    } else if (targetBranch != null) {
        return null
    }
    var removed = this
    for (id in idSet) {
        removed = removed.removeItem(id)
    }
    val remaining = removed.actionChildrenOf(targetParentId, targetBranch) ?: return null
    val insertAt = targetIndex.coerceIn(0, remaining.size)
    return when {
        targetParentId == null -> removed.toMutableList().apply { addAll(insertAt, sources) }
        targetBranch == null -> removed.updateItem(targetParentId) { parent ->
            val children = parent.children.toMutableList().apply { addAll(insertAt, sources) }
            parent.copy(children = children)
        }
        else -> removed.updateItem(targetParentId) { parent ->
            parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                if (index != targetBranch) branch else {
                    val children = branch.children.toMutableList().apply { addAll(insertAt, sources) }
                    branch.copy(children = children)
                }
            })
        }
    }
}

/** Compact "音量上 · 长按" summary for the three key triggers. */
private fun keySummary(parameter: String): String {
    val codes = Regex("\\d+").findAll(parameter)
        .mapNotNull { it.value.toIntOrNull() }
        .filter { it in 1..1023 }
        .distinct()
        .toList()
    val gesture = when {
        parameter.contains("triple") || parameter.contains("三击") -> "三击"
        parameter.contains("double") || parameter.contains("双击") -> "双击"
        parameter.contains("long") || parameter.contains("长按") -> "长按"
        parameter.contains("press") || parameter.contains("单击") -> "单击"
        else -> ""
    }
    if (codes.isEmpty()) return parameter
    val keys = codes.take(2).joinToString(" + ") { KeyCodeNames.label(it) }
    val intercept = parameter.split('|').any { it.trim() == "on" }
    val parts = buildList {
        add(keys)
        if (codes.size < 2) add(gesture)
        if (intercept) add("拦截")
    }
    return parts.filter { it.isNotEmpty() }.joinToString(" · ")
}
