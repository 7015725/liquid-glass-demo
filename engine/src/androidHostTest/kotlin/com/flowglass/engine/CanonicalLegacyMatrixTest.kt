package com.flowglass.engine

import kotlinx.serialization.json.*
import kotlin.test.*

class CanonicalLegacyMatrixTest {
    private fun migrate(meta: ComponentMeta, parameter: String, version: Int = 1): RuleComponent {
        val item = buildJsonObject { put("id", 2); put("name", meta.name); put("parameter", parameter); put("ic", "Bolt") }
        val source = buildJsonObject {
            put("version", version)
            put("autoCmds", buildJsonArray { add(buildJsonObject {
                put("id", 1); put("auto", true); put("ic", "Bolt"); put("title", "用户标题"); put("desc", "")
                put(when (meta.kind) { ComponentKind.TRIGGER -> "triggers"; ComponentKind.CONDITION -> "conditions"; ComponentKind.ACTION -> "actions" }, buildJsonArray { add(item) })
            }) })
        }
        val document = LegacyCommandMigration.migrate(source.toString())
        assertEquals(OutputCatalog.normalizeDocument(document), RuleJson.decode(RuleJson.encode(document)))
        val rule = document.rules.single()
        return (rule.triggers + rule.conditions + rule.actions).single()
    }

    @Test fun everyBuiltInMigratesItsV05DefaultThroughRealLegacyDocument() {
        // Golden values transcribed from v0.5.0 CommandCatalog (main@1b7d67d), the 1b-1
        // triggers and the 1b-2 additions. Keyed by type id so registry order is not part of
        // the contract; every built-in must have an entry and no stale entries may remain.
        val expected = mapOf(
            "trigger.time" to "08:00|每天", "trigger.screen_on" to "", "trigger.screen_off" to "",
            "trigger.user_present" to "", "trigger.power_connected" to "",
            "trigger.power_disconnected" to "", "trigger.battery_level" to "低于|20%",
            "trigger.boot_completed" to "", "trigger.battery_low" to "20%",
            "trigger.charging" to "开始充电",
            "trigger.wifi" to "已连接||精确", "trigger.bluetooth" to "已连接||包含",
            "trigger.notification" to "||||||任意|包含", "trigger.app_foreground" to "切到前台|应用包名",
            "trigger.headset" to "已插入|任意耳机",
            "trigger.location_enter" to "公司", "trigger.location_exit" to "家",
            "condition.time_range" to "08:00–22:00", "condition.weekday" to "工作日",
            "condition.battery_range" to "20%–80%", "condition.charging" to "充电中",
            "condition.screen_state" to "已亮屏", "condition.network_type" to "WiFi",
            "condition.dnd_state" to "已关闭",
            "action.wifi_switch" to "开启", "action.bluetooth_switch" to "开启",
            "action.dnd_switch" to "开启", "action.set_brightness" to "50%",
            "action.set_volume" to "50%", "action.launch_app" to "应用包名",
            "action.post_notification" to "任务已完成", "action.copy_clipboard" to "待复制文本",
            "action.delay" to "1 秒", "action.root_shell" to "echo 流光",
            "action.http_request" to "GET https://example.com",
            "action.vibrate" to "500 毫秒", "action.flashlight" to "切换",
            "action.ringer_mode" to "响铃", "action.media_control" to "播放",
            "action.open_url" to "https://example.com", "action.speak" to "你好，流光",
            "action.toast" to "任务已完成", "action.screen_timeout" to "30 秒",
            "action.auto_rotate" to "开启", "action.global_action" to "主页",
            "action.airplane_mode" to "开启", "action.mobile_data" to "开启",
        )
        // Task-chain blocks did not exist in v0.5, so they have no legacy text form.
        val legacyComponents = BuiltInComponents.all.filter {
            it.block == null && it.typeId != "condition.variable" &&
                it.typeId !in setOf(
                    "action.script", // introduced in 0.8, no v0.5 form
                    "action.java_code", // 新增动作，无 v0.5 文本形态
                    "action.force_stop", // alpha11, root-only
                    "trigger.app_process", "trigger.app_crash", "condition.app_process_state",
                    "trigger.keyguard", // alpha8
                    "trigger.media", // alpha9
                    "trigger.foreground_service", // alpha10
                    "trigger.app_method_call", // alpha21, no v0.5 form
                    "trigger.system_time_changed", "trigger.next_alarm_changed",
                    "trigger.storage_media", "trigger.battery_full", "trigger.battery_overheat",
                    "trigger.shutdown", "trigger.storage_low", "trigger.locale_changed",
                    "trigger.package_change", "trigger.wallpaper_changed", "trigger.setting_changed",
                    "trigger.tick", "trigger.accessibility_changed", // added after v0.5
                    "trigger.intent_received", "trigger.http_request",
                    "trigger.quick_setting", "trigger.share_received",
                    "trigger.clipboard_changed", "action.open_clipboard_history", "action.input_text",
                    "trigger.call_state", "trigger.sms_received", "trigger.missed_call",
                    "trigger.notification_removed", "trigger.media_track", "trigger.calendar_changed",
                    "trigger.key_event", "trigger.key_advanced", "trigger.key_combine", // 无 v0.5 形态
                    "trigger.wifi_status", "trigger.wifi_signal", "trigger.bluetooth_status",
                    "trigger.mobile_data_status", "trigger.location_status", "trigger.dnd_status",
                    "trigger.dark_mode_status", "trigger.power_save_status", "trigger.usb_device",
                    "trigger.screen_rotation", "trigger.notification_updated", // A1 新增
                    "trigger.time_random", "trigger.time_fixed", "trigger.battery_temperature",
                    "trigger.first_unlock", "trigger.vpn_status", "trigger.broadcast", // A2 新增
                    "trigger.app_foreground_any", "trigger.activity", "trigger.task_removed", // C1 新增
                    "trigger.window_focus", "trigger.audio_focus", "trigger.ime_visibility",
                    "trigger.screen_node", "trigger.logcat", // C2/C3 新增
                    "trigger.edge_gesture", "trigger.screen_gesture", "trigger.corner_swipe",
                    "trigger.back_nav", "trigger.qs_tile", "trigger.menu_action",
                    "trigger.browser_url", "trigger.shortcut", // C3 手势与点击
                    "trigger.back_nav_start", "trigger.back_nav_done",
                    "trigger.dynamic_shortcut", "trigger.browser_intercept", // C3 对齐
                    "trigger.shade", // alpha204, no v0.5 form
                    "condition.charge_type", "condition.keyguard_locked", "condition.screen_orientation",
                    "condition.ringer_mode", "condition.airplane_mode", "condition.call_state",
                    "condition.headset_connected", "condition.available_memory", "condition.flashlight_state",
                    "condition.screen_on_duration", "condition.wifi_connected", "condition.wifi_signal",
                    "condition.bluetooth_connected", "condition.mobile_data", "condition.vpn_connected",
                    "condition.foreground_app", "condition.current_activity", "condition.app_has_notification",
                    "condition.app_window_focus", "condition.app_audio_focus", "condition.ime_visible",
                    "condition.notification_panel", "condition.qs_tile_state", "condition.screen_node_exists",
                    "condition.screen_node_text", "condition.screen_color_match", "condition.rule_enabled",
                    "condition.js_expression", "condition.trigger_count", // 条件体系扩展，无 v0.5 形态
                    "condition.calendar_day_type", "condition.screen_stay_awake",
                    "condition.sensors_off", "condition.always_true",
                    "condition.service_running", "condition.app_has_task",
                    "condition.bluetooth_nearby", // 条件对齐扩展，无 v0.5 形态
                    "condition.screen_image_exists", "condition.screen_region_stable", // Phase 3 原生视觉条件，无 v0.5 形态
                    "condition.screen_text_ocr", // Phase 4 离线 OCR 条件，无 v0.5 形态
                    "action.auto_brightness", "action.dark_mode", "action.location_switch",
                    "action.nfc_switch", "action.hotspot_switch", "action.master_sync",
                    "action.screen_power", "action.stay_awake", "action.adjust_volume",
                    "action.screen_rotation", "action.play_ringtone", "action.audio_focus",
                    "action.sensors_off", "action.wifi_connect", "action.sim_network",
                    "action.start_activity", "action.app_state", "action.service_control",
                    "action.switch_last_app", "action.get_app_info",
                    "action.expand_panel", "action.remove_notification", "action.click_notification",
                    "action.read_clipboard", "action.regex_match", "action.regex_replace",
                    "action.text_process", "action.set_rule_enabled", "action.stop_all_runs",
                    "action.tap", "action.swipe", "action.inject_key",
                    "action.click_node", "action.read_node_text", "action.scroll_page",
                    "action.text_edit_action", "action.wait_ui_idle", "action.take_screenshot",
                    "action.find_color", "action.find_image",
                    "action.ocr_screen", "action.click_ocr_text", "action.speech_to_text",
                    "action.show_dialog", "action.show_danmu", "action.screen_flash",
                    "action.display_image", "action.download_file", "action.share_content",
                    "action.get_location", "action.map_navigate", "action.send_sms",
                    "action.set_wallpaper", "action.audio_record", "action.get_screen_on_time",
                    "action.biometric_verify", "action.qr_code", "action.quick_panel",
                    "action.show_floating_tool", "action.close_floating_tool", // 动作体系扩展，无 v0.5 形态
                )
        }
        assertEquals(expected.keys, legacyComponents.map { it.typeId }.toSet())
        for (meta in legacyComponents) {
            val text = expected.getValue(meta.typeId)
            for (version in listOf(1, 2)) {
                val component = migrate(meta, text, version)
                assertEquals(meta.typeId, component.type, meta.name)
                val expectedParams = if (meta.typeId.startsWith("trigger.location_")) {
                    // v0.5 labels are preserved as an editable location without coordinates.
                    mapOf("location" to JsonPrimitive(text), "radius" to JsonPrimitive(500))
                } else meta.params.associate { it.key to it.defaultValue }
                assertEquals(expectedParams, component.params, meta.name)
                val formatted = ParameterCodec.formatComponent(meta, component.params)
                assertEquals(if (meta.typeId == "action.post_notification") "|$text" else text, formatted, meta.name)
            }
        }
    }

    @Test fun everyConstrainedBuiltinPreservesUnparseableTextAsWholeUnknownItem() {
        val constrained = BuiltInComponents.all.filter { meta ->
            meta.params.any { it.type !in setOf(ParamType.TEXT, ParamType.MULTILINE_TEXT, ParamType.APPLICATION) } &&
                meta.typeId != "action.post_notification" && meta.typeId != "action.toast"
        }
        assertTrue(constrained.isNotEmpty())
        for (meta in constrained) for (invalid in listOf("", "\t\n", "错误 | 保留\n原文")) {
            val component = migrate(meta, invalid)
            assertEquals("legacy.unknown", component.type, meta.name)
            assertEquals(mapOf("name" to JsonPrimitive(meta.name), "parameter" to JsonPrimitive(invalid),
                "icon" to JsonPrimitive("Bolt"), "raw" to JsonPrimitive("${meta.name}：$invalid")), component.params)
        }
    }

    @Test fun freeTextAndApplicationPreserveArbitraryTextIncludingEmptyAndWhitespace() {
        val postV05 = setOf(
            "action.force_stop",
            "trigger.app_method_call",
            "trigger.task_removed",
            "trigger.logcat",
            "action.get_app_info",
            "action.take_screenshot",
            "action.quick_panel",
            "action.show_floating_tool",
            "action.close_floating_tool",
            "action.noop",
        )
        val metas = BuiltInComponents.all.filter {
            it.typeId !in postV05 &&
                it.params.size == 1 &&
                it.params.single().type in setOf(ParamType.TEXT, ParamType.MULTILINE_TEXT, ParamType.APPLICATION)
        }
        assertTrue(metas.isNotEmpty())
        for (meta in metas) for (text in listOf("", "\t\n", "引号\" | JSON { } 中文\n第二行")) {
            val component = migrate(meta, text)
            assertEquals(meta.typeId, component.type)
            assertEquals(JsonPrimitive(text), component.params[meta.params.single().key])
        }
    }

    @Test fun rangeAndDurationMigrationDoNotSilentlyClampOrLosePrecision() {
        val delay = BuiltInComponents.all.single { it.typeId == "action.delay" }
        assertEquals(JsonPrimitive(1200000), migrate(delay, "20 分钟").params["duration"])
        assertEquals("legacy.unknown", migrate(delay, "0.0001 秒").type)
        val battery = BuiltInComponents.all.single { it.typeId == "condition.battery_range" }
        assertEquals("legacy.unknown", migrate(battery, "80%–20%").type)
        assertEquals("legacy.unknown", migrate(battery, "20%–120%").type)
        val clock = BuiltInComponents.all.single { it.typeId == "condition.time_range" }
        assertEquals(RuleJson.format.parseToJsonElement("""{"from":"22:00","to":"07:00"}"""), migrate(clock, "22:00–07:00").params["range"])
    }

    @Test fun allEnumLabelsAndCanonicalTokensMigrateToValues() {
        val a1Triggers = setOf(
            "trigger.wifi_status", "trigger.wifi_signal", "trigger.bluetooth_status",
            "trigger.mobile_data_status", "trigger.location_status", "trigger.dnd_status",
            "trigger.dark_mode_status", "trigger.power_save_status", "trigger.usb_device",
            "trigger.screen_rotation", "trigger.notification_updated",
            "trigger.time_random", "trigger.time_fixed", "trigger.battery_temperature",
            "trigger.first_unlock", "trigger.vpn_status", "trigger.broadcast",
            "trigger.app_foreground_any", "trigger.activity", "trigger.task_removed",
            "trigger.window_focus", "trigger.audio_focus", "trigger.ime_visibility",
            "trigger.screen_node", "trigger.logcat",
            "trigger.edge_gesture", "trigger.screen_gesture", "trigger.corner_swipe",
            "trigger.back_nav", "trigger.qs_tile", "trigger.menu_action",
            "trigger.browser_url", "trigger.shortcut",
            "trigger.back_nav_start", "trigger.back_nav_done",
            "trigger.dynamic_shortcut", "trigger.browser_intercept",
            "trigger.shade",
            "condition.charge_type", "condition.keyguard_locked", "condition.screen_orientation",
            "condition.ringer_mode", "condition.airplane_mode", "condition.call_state",
            "condition.headset_connected", "condition.available_memory", "condition.flashlight_state",
            "condition.screen_on_duration", "condition.wifi_connected", "condition.wifi_signal",
            "condition.bluetooth_connected", "condition.mobile_data", "condition.vpn_connected",
            "condition.foreground_app", "condition.current_activity", "condition.app_has_notification",
            "condition.app_window_focus", "condition.app_audio_focus", "condition.ime_visible",
            "condition.notification_panel", "condition.qs_tile_state", "condition.screen_node_exists",
            "condition.screen_node_text", "condition.screen_color_match", "condition.rule_enabled",
            "condition.js_expression", "condition.trigger_count",
            "condition.calendar_day_type", "condition.screen_stay_awake",
            "condition.sensors_off", "condition.always_true",
            "condition.service_running", "condition.app_has_task",
            "condition.bluetooth_nearby",
            "condition.screen_image_exists", "condition.screen_region_stable",
            "condition.screen_text_ocr",
            "action.auto_brightness", "action.dark_mode", "action.location_switch",
            "action.nfc_switch", "action.hotspot_switch", "action.master_sync",
            "action.screen_power", "action.screen_rotation", "action.sensors_off",
            "action.expand_panel", "action.scroll_page", "action.text_edit_action",
            "action.get_location",
        )
        for (meta in BuiltInComponents.all.filter {
            it.typeId != "trigger.keyguard" && it.typeId !in a1Triggers // no v0.5 legacy form
        }.filter { it.params.singleOrNull()?.type in setOf(ParamType.TRI_STATE, ParamType.ENUM) }) {
            val spec = meta.params.single()
            for (option in spec.options) for (input in listOf(option.label, option.value)) {
                assertEquals(JsonPrimitive(option.value), migrate(meta, input).params[spec.key])
            }
        }
    }

    @Test
    fun oldFieldCountsGainNewFilterDefaultsWithoutBecomingUnknown() {
        fun meta(typeId: String) = BuiltInComponents.all.single { it.typeId == typeId }
        fun parsed(typeId: String, text: String) = ParameterCodec.parseComponent(meta(typeId), text)

        val notification = parsed("trigger.notification", "com.app|标题|正文")
        assertEquals(JsonPrimitive("com.app"), notification["app"])
        assertEquals(JsonPrimitive("标题"), notification["title"])
        assertEquals(JsonPrimitive("正文"), notification["text"])
        assertEquals(JsonPrimitive("contains"), notification["matchMode"])

        val notificationSeven = parsed("trigger.notification", "com.app|标题|正文||||任意")
        assertEquals(JsonPrimitive("contains"), notificationSeven["matchMode"])

        val removed = parsed("trigger.notification_removed", "com.app|标题|正文")
        assertEquals(JsonPrimitive("contains"), removed["matchMode"])
        assertEquals(JsonPrimitive("any"), removed["ongoing"])

        val sms = parsed("trigger.sms_received", "10086|验证码")
        assertEquals(JsonPrimitive("contains"), sms["matchMode"])

        val wifi = parsed("trigger.wifi", "已连接|Home")
        assertEquals(JsonPrimitive("exact"), wifi["matchMode"])

        val bluetooth = parsed("trigger.bluetooth", "已连接|Buds")
        assertEquals(JsonPrimitive("contains"), bluetooth["matchMode"])
    }

    @Test fun notificationKeepsBothFieldsAndAllBodySeparators() {
        val meta = BuiltInComponents.all.single { it.typeId == "action.post_notification" }
        assertEquals(
            mapOf(
                "title" to JsonPrimitive("标题"),
                "content" to JsonPrimitive("内容|第二段\n末行"),
                "mode" to JsonPrimitive("system"),
                "toastDuration" to JsonPrimitive("short"),
            ),
            migrate(meta, "标题|内容|第二段\n末行").params,
        )
    }

    @Test fun noParameterComponentCannotSilentlyDiscardUnexpectedText() {
        val meta = BuiltInComponents.all.single { it.typeId == "trigger.boot_completed" }
        assertEquals("legacy.unknown", migrate(meta, "保留文字").type)
    }
}
