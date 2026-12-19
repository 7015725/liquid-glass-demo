package com.flowglass.demo.system.exec

import android.content.Context
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.engine.ExecutionLayer

/**
 * Host-side implementation registry. A structural test compares this registry with
 * [com.flowglass.engine.BuiltInActions.metadata] so a component cannot declare a layer without
 * a handler, or ship a handler without declaring it.
 */
internal object ActionLayers {
    val normalTypes: Set<String> = setOf(
        "action.wifi_switch", "action.bluetooth_switch", "action.dnd_switch",
        "action.set_brightness", "action.set_volume", "action.launch_app",
        "action.post_notification", "action.copy_clipboard", "action.open_clipboard_history", "action.delay",
        "action.input_text",
        "action.http_request", "action.vibrate", "action.flashlight", "action.ringer_mode",
        "action.media_control", "action.open_url", "action.speak", "action.toast",
        "action.screen_timeout", "action.auto_rotate", "action.global_action",
        "action.airplane_mode", "action.mobile_data", "action.script", "action.java_code",
        // Phase 1
        "action.auto_brightness", "action.location_switch", "action.nfc_switch",
        "action.hotspot_switch", "action.master_sync", "action.screen_power",
        "action.stay_awake", "action.adjust_volume", "action.screen_rotation",
        "action.play_ringtone", "action.audio_focus",
        "action.start_activity", "action.switch_last_app", "action.get_app_info",
        "action.expand_panel", "action.remove_notification", "action.click_notification",
        "action.read_clipboard", "action.regex_match", "action.regex_replace",
        "action.text_process", "action.set_rule_enabled", "action.stop_all_runs",
        // Phase 2
        "action.tap", "action.swipe", "action.click_node", "action.read_node_text",
        "action.scroll_page", "action.text_edit_action", "action.wait_ui_idle",
        "action.take_screenshot", "action.find_color", "action.find_image",
        "action.ocr_screen", "action.click_ocr_text", "action.speech_to_text",
        // Phase 3
        "action.show_dialog", "action.show_danmu", "action.screen_flash", "action.display_image",
        "action.download_file", "action.share_content", "action.get_location",
        "action.map_navigate", "action.send_sms", "action.set_wallpaper",
        "action.audio_record", "action.get_screen_on_time", "action.biometric_verify",
        "action.qr_code", "action.quick_panel",
        "action.show_floating_tool", "action.close_floating_tool",
    )

    val rootTypes: Set<String> = setOf(
        "action.wifi_switch", "action.bluetooth_switch", "action.launch_app",
        "action.root_shell", "action.airplane_mode", "action.mobile_data",
        "action.dnd_switch", "action.set_brightness", "action.screen_timeout",
        "action.auto_rotate", "action.global_action", "action.force_stop",
        "action.input_text",
        // Phase 1
        "action.auto_brightness", "action.dark_mode", "action.location_switch",
        "action.nfc_switch", "action.hotspot_switch", "action.master_sync",
        "action.screen_power", "action.stay_awake", "action.screen_rotation",
        "action.sensors_off", "action.wifi_connect", "action.sim_network",
        "action.start_activity", "action.app_state", "action.service_control",
        "action.switch_last_app", "action.expand_panel",
        // Phase 2
        "action.tap", "action.swipe", "action.inject_key",
        "action.take_screenshot", "action.find_color", "action.find_image",
        "action.ocr_screen", "action.click_ocr_text",
        "action.qr_code",
    )

    fun hasImplementation(typeId: String, layer: ExecutionLayer): Boolean = when (layer) {
        ExecutionLayer.NORMAL -> typeId in normalTypes
        ExecutionLayer.ROOT -> typeId in rootTypes
        ExecutionLayer.XPOSED -> false
    }

    suspend fun run(
        context: Context,
        cmd: Cmd,
        task: CommandItem,
        selection: LayerSelection,
        scriptVariables: com.flowglass.engine.ScriptVariableAccess? = null,
        ruleToggler: (suspend (String, String) -> TaskOutcome)? = null,
        stopAllRuns: (suspend () -> Int)? = null,
        adHocRunner: (suspend (String, List<com.flowglass.engine.RuleComponent>, String, Map<String, Any?>) -> Unit)? = null,
    ): TaskOutcome = when (selection.layer) {
        ExecutionLayer.NORMAL -> NormalTasks.run(
            context, cmd, task, scriptVariables, ruleToggler, stopAllRuns, adHocRunner,
        )
        ExecutionLayer.ROOT -> {
            val root = selection.rootInfo
                ?: return TaskOutcome(StepStatus.FAILURE, "Root 层已选中，但授权信息缺失")
            RootTasks.run(context, cmd, task, root)
        }
        ExecutionLayer.XPOSED -> TaskOutcome(StepStatus.FAILURE, "该动作没有 LSPosed 实现")
    }
}
