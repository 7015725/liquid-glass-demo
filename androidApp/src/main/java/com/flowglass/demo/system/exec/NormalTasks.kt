package com.flowglass.demo.system.exec

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import com.flowglass.engine.ScriptVariableAccess

/**
 * Normal-layer action implementations. They must never probe Root; Root is a separate handler
 * selected by [LayerResolver], so a normal fallback cannot accidentally re-enter the Root path.
 */
internal object NormalTasks {
    suspend fun run(
        context: Context,
        cmd: Cmd,
        task: CommandItem,
        scriptVariables: ScriptVariableAccess? = null,
        ruleToggler: (suspend (String, String) -> TaskOutcome)? = null,
        stopAllRuns: (suspend () -> Int)? = null,
        adHocRunner: (suspend (String, List<com.flowglass.engine.RuleComponent>, String, Map<String, Any?>) -> Unit)? = null,
    ): TaskOutcome {
        val typeId = task.typeId ?: com.flowglass.engine.BuiltInActions.metadata
            .firstOrNull { it.name == task.name }?.typeId
        return when (typeId) {
            "action.copy_clipboard" -> withContext(Dispatchers.IO) {
                val backend = com.flowglass.demo.system.privileged.PrivilegedDaemons.shizukuBackendOrNull()
                if (backend != null &&
                    backend.setClipboard(task.parameter, timeoutMs = 3_000L) is com.flowglass.demo.system.privileged.PrivilegedResult.Ok
                ) {
                    TaskOutcome(StepStatus.SUCCESS, "已复制到剪贴板（Shizuku）")
                } else withContext(Dispatchers.Main.immediate) {
                    val manager = checkNotNull(context.getSystemService(ClipboardManager::class.java)) { "剪贴板服务不可用" }
                    manager.setPrimaryClip(ClipData.newPlainText(cmd.title, task.parameter))
                    TaskOutcome(StepStatus.SUCCESS, "已复制到剪贴板")
                }
            }
            "action.input_text" -> TextInputTask.run(context, task.parameter, null)
            "action.open_clipboard_history" -> withContext(Dispatchers.Main.immediate) {
                val shown = com.flowglass.demo.system.clipboard.ClipboardOverlay.show(context)
                if (shown) TaskOutcome(StepStatus.SUCCESS, "已打开全局剪贴板")
                else TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
            }
            "action.delay" -> {
                val millis = TaskParameters.delayMillis(task.parameter)
                kotlinx.coroutines.delay(millis)
                TaskOutcome(StepStatus.SUCCESS, "已等待 $millis 毫秒")
            }
            "action.set_volume" -> {
                val percent = TaskParameters.percent(task.parameter)
                val audio = checkNotNull(context.getSystemService(android.media.AudioManager::class.java)) { "音频服务不可用" }
                val stream = android.media.AudioManager.STREAM_MUSIC
                val value = java.lang.Math.round(audio.getStreamMaxVolume(stream) * percent / 100).toInt()
                audio.setStreamVolume(stream, value, 0)
                TaskOutcome(StepStatus.SUCCESS, "媒体音量已设为 $percent%")
            }
            "action.post_notification" -> {
                val spec = TaskParameters.notification(task.parameter)
                val missing = android.os.Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                val manager = checkNotNull(context.getSystemService(android.app.NotificationManager::class.java)) { "通知服务不可用" }
                val canNotify = !missing && manager.areNotificationsEnabled()
                val toast = if (spec.mode == "toast" || spec.mode == "both") {
                    SystemActions.showToast(context, spec.toastText, spec.toastDuration)
                } else null
                if (spec.mode == "toast") return toast!!
                if (!canNotify) {
                    val suffix = if (toast != null && toast.status == StepStatus.SUCCESS) "，已显示 Toast" else ""
                    return TaskOutcome(StepStatus.FAILURE, "缺少通知权限$suffix")
                }
                val channel = "command_notifications"
                manager.createNotificationChannel(android.app.NotificationChannel(channel, "指令通知", android.app.NotificationManager.IMPORTANCE_DEFAULT))
                val title = spec.title.ifBlank { cmd.title }
                val notification = android.app.Notification.Builder(context, channel)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title).setContentText(spec.content).setAutoCancel(true).build()
                manager.notify("command:${cmd.id}:${task.id}", 0, notification)
                if (spec.mode == "both") {
                    if (toast?.status == StepStatus.SUCCESS) TaskOutcome(StepStatus.SUCCESS, "已发送通知，并显示 Toast")
                    else TaskOutcome(StepStatus.FAILURE, "已发送通知，但显示 Toast 失败")
                } else TaskOutcome(StepStatus.SUCCESS, "已发送通知")
            }
            "action.dnd_switch" -> {
                val mode = TaskParameters.mode(task.parameter)
                val manager = checkNotNull(context.getSystemService(android.app.NotificationManager::class.java)) { "通知服务不可用" }
                if (!manager.isNotificationPolicyAccessGranted) TaskOutcome(StepStatus.FAILURE, "缺少勿扰权限")
                else {
                    val filter = manager.currentInterruptionFilter
                    check(mode != SwitchMode.TOGGLE || filter != android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN) { "无法读取勿扰状态" }
                    val enabled = when (mode) {
                        SwitchMode.ON -> true
                        SwitchMode.OFF -> false
                        SwitchMode.TOGGLE -> filter == android.app.NotificationManager.INTERRUPTION_FILTER_ALL
                    }
                    manager.setInterruptionFilter(if (enabled) android.app.NotificationManager.INTERRUPTION_FILTER_NONE else android.app.NotificationManager.INTERRUPTION_FILTER_ALL)
                    TaskOutcome(StepStatus.SUCCESS, if (enabled) "勿扰已开启" else "勿扰已关闭")
                }
            }
            "action.set_brightness" -> withContext(Dispatchers.IO) {
                BrightnessControl.setNormal(context, task.parameter)
            }
            "action.launch_app" -> {
                val requested = task.parameter.trim()
                require(requested.isNotEmpty()) { "参数格式不正确：期望 应用包名或应用名称" }
                val detail = LaunchableApps.launch(context, requested, allowRootFallback = false)
                TaskOutcome(StepStatus.SUCCESS, detail)
            }
            "action.script" -> withContext(Dispatchers.Default) {
                runInterruptible { ScriptTask.run(context, cmd, task, scriptVariables) }
            }
            "action.java_code" -> withContext(Dispatchers.Default) {
                runInterruptible { JavaCodeTask.run(context, cmd, task, scriptVariables) }
            }
            "action.http_request" -> HttpTask.run(TaskParameters.http(task.parameter), context = context)
            // Root-only actions deliberately have no normal implementation. The resolver never
            // selects NORMAL for them; this guard catches a hand-edited/legacy call.
            "action.root_shell" ->
                TaskOutcome(StepStatus.FAILURE, "该动作需要 Root 权限，当前没有可用的普通实现")
            "action.airplane_mode" -> openSettings(context, Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            "action.mobile_data" -> openSettings(context, Settings.ACTION_WIRELESS_SETTINGS)
            "action.vibrate" -> SystemActions.vibrate(context, task.parameter)
            "action.flashlight" -> SystemActions.flashlight(context, task.parameter)
            "action.ringer_mode" -> SystemActions.ringerMode(context, task.parameter)
            "action.media_control" -> SystemActions.mediaControl(context, task.parameter)
            "action.open_url" -> SystemActions.openUrl(context, task.parameter)
            "action.speak" -> SystemActions.speak(context, task.parameter)
            "action.toast" -> SystemActions.toast(context, task.parameter)
            "action.screen_timeout" -> SystemActions.screenTimeout(context, task.parameter)
            "action.auto_rotate" -> SystemActions.autoRotate(context, task.parameter)
            "action.global_action" -> SystemActions.globalAction(context, task.parameter)
            "action.wifi_switch" -> RadioTask.openPanel(context, "开关 WiFi")
            "action.bluetooth_switch" -> RadioTask.openPanel(context, "开关蓝牙")
            // Phase 1: System & Hardware
            "action.auto_brightness" -> SystemControlActions.autoBrightnessNormal(context, task.parameter)
            "action.location_switch" -> SystemControlActions.locationSwitchNormal(context)
            "action.nfc_switch" -> SystemControlActions.nfcSwitchNormal(context)
            "action.hotspot_switch" -> SystemControlActions.hotspotSwitchNormal(context)
            "action.master_sync" -> SystemControlActions.masterSyncNormal(task.parameter)
            "action.screen_power" -> SystemControlActions.screenPowerNormal(context, task.parameter)
            "action.stay_awake" -> SystemControlActions.stayAwakeNormal(context, task.parameter)
            "action.adjust_volume" -> SystemControlActions.adjustVolume(context, task.parameter)
            "action.screen_rotation" -> SystemControlActions.screenRotationNormal(context, task.parameter)
            "action.play_ringtone" -> SystemControlActions.playRingtone(context, task.parameter)
            "action.audio_focus" -> SystemControlActions.audioFocus(context, task.parameter)
            // Phase 1: App, Notification & Text
            "action.start_activity" -> AppControlActions.startActivityNormal(context, task.parameter)
            "action.switch_last_app" -> AppControlActions.switchLastAppNormal()
            "action.get_app_info" -> AppControlActions.getAppInfo(context, task.parameter)
            "action.expand_panel" -> AppControlActions.expandPanelNormal(task.parameter)
            "action.remove_notification" -> AppControlActions.removeNotification(task.parameter)
            "action.click_notification" -> AppControlActions.clickNotification(task.parameter)
            "action.read_clipboard" -> AppControlActions.readClipboard(context)
            "action.regex_match" -> runTextAction("action.regex_match", task.parameter) {
                com.flowglass.engine.TextActions.regexMatch(it)
            }
            "action.regex_replace" -> runTextAction("action.regex_replace", task.parameter) {
                com.flowglass.engine.TextActions.regexReplace(it)
            }
            "action.text_process" -> runTextAction("action.text_process", task.parameter) {
                com.flowglass.engine.TextActions.textProcess(it)
            }
            "action.set_rule_enabled" -> {
                val params = parseActionParams("action.set_rule_enabled", task.parameter)
                val targetRule = params.str("rule").trim()
                val mode = params.str("mode", "on")
                if (targetRule.isEmpty()) {
                    TaskOutcome(StepStatus.FAILURE, "请指定目标自动指令")
                } else {
                    ruleToggler?.invoke(targetRule, mode)
                        ?: TaskOutcome(StepStatus.FAILURE, "当前环境不支持启停指令")
                }
            }
            "action.stop_all_runs" -> {
                val stop = stopAllRuns
                    ?: return TaskOutcome(StepStatus.FAILURE, "当前环境不支持停止所有指令")
                val count = stop()
                TaskOutcome(StepStatus.SUCCESS, "已停止 $count 个运行中的指令")
            }
            // Phase 2: Screen Automation & Input
            "action.tap" -> ScreenInputActions.tapNormal(task.parameter, context)
            "action.swipe" -> ScreenInputActions.swipeNormal(task.parameter, context)
            "action.click_node" -> ScreenInputActions.clickNode(task.parameter)
            "action.read_node_text" -> ScreenInputActions.readNodeText(task.parameter)
            "action.scroll_page" -> ScreenInputActions.scrollPage(task.parameter)
            "action.text_edit_action" -> ScreenInputActions.textEditAction(task.parameter)
            "action.wait_ui_idle" -> ScreenInputActions.waitUiIdle(task.parameter)
            "action.take_screenshot" -> ScreenInputActions.takeScreenshotNormal(context, task.parameter)
            "action.find_color" -> ScreenInputActions.findColorNormal(task.parameter)
            "action.find_image" -> com.flowglass.demo.system.vision.ScreenVisionActions.findImageNormal(context, task.parameter)
            "action.ocr_screen" -> com.flowglass.demo.system.ext.ExtensionRuntimeActions.ocrScreenNormal(context, task.parameter)
            "action.click_ocr_text" -> com.flowglass.demo.system.ext.ExtensionRuntimeActions.clickOcrTextNormal(context, task.parameter)
            "action.speech_to_text" -> com.flowglass.demo.system.ext.ExtensionRuntimeActions.speechToTextNormal(context, task.parameter)
            // Phase 3: Interactive Overlays, Network & Life
            "action.show_dialog" -> ActionOverlays.showDialog(context, task.parameter)
            "action.show_danmu" -> ActionOverlays.showDanmu(context, task.parameter)
            "action.screen_flash" -> ActionOverlays.screenFlash(context, task.parameter)
            "action.display_image" -> ActionOverlays.displayImage(context, task.parameter)
            "action.download_file" -> LifeAndNetworkActions.downloadFile(context, task.parameter)
            "action.share_content" -> LifeAndNetworkActions.shareContent(context, task.parameter)
            "action.get_location" -> LifeAndNetworkActions.getLocation(context, task.parameter)
            "action.map_navigate" -> LifeAndNetworkActions.mapNavigate(context, task.parameter)
            "action.send_sms" -> LifeAndNetworkActions.sendSms(context, task.parameter)
            "action.set_wallpaper" -> LifeAndNetworkActions.setWallpaper(context, task.parameter)
            "action.audio_record" -> LifeAndNetworkActions.audioRecord(context, task.parameter)
            "action.get_screen_on_time" -> LifeAndNetworkActions.getScreenOnTime(context)
            "action.biometric_verify" -> LifeAndNetworkActions.biometricVerify(context, task.parameter)
            "action.qr_code" -> LifeAndNetworkActions.qrCode(context, task.parameter)
            "action.quick_panel" -> com.flowglass.demo.system.quickpanel.QuickPanelOverlay.trigger(context, task.parameter)
            "action.show_floating_tool" -> {
                val captured = buildMap<String, Any?> {
                    val vars = scriptVariables
                    if (vars != null) {
                        for (name in vars.names()) {
                            // Globals stay live at button-trigger time; capture non-global context.
                            if (name.startsWith("global.")) continue
                            put(name, vars.read(name))
                        }
                    }
                }
                com.flowglass.demo.system.floatingtool.FloatingToolManager.show(
                    context = context,
                    rawParam = task.parameter,
                    capturedVariables = captured,
                    sourceCmdId = cmd.id,
                    sourceCmdTitle = cmd.title,
                    adHocRunner = adHocRunner,
                )
            }
            "action.close_floating_tool" -> com.flowglass.demo.system.floatingtool.FloatingToolManager.close(
                context = context,
                rawParam = task.parameter,
            )
            else -> TaskOutcome(StepStatus.SKIPPED, "暂不支持该任务")
        }
    }

    private fun runTextAction(
        typeId: String,
        raw: String,
        action: (com.flowglass.engine.RuleComponent) -> com.flowglass.engine.ActionOutcome,
    ): TaskOutcome {
        val params = parseActionParams(typeId, raw)
        val outcome = action(com.flowglass.engine.RuleComponent(type = typeId, params = params))
        return TaskOutcome(
            status = when (outcome.status) {
                com.flowglass.engine.StepStatus.SUCCESS -> StepStatus.SUCCESS
                com.flowglass.engine.StepStatus.FAILURE -> StepStatus.FAILURE
                com.flowglass.engine.StepStatus.SKIPPED -> StepStatus.SKIPPED
            },
            detail = outcome.detail,
            outputs = outcome.outputs,
        )
    }

    private suspend fun openSettings(context: Context, action: String): TaskOutcome =
        withContext(Dispatchers.Main.immediate) {
            try {
                context.startActivity(
                    Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                TaskOutcome(StepStatus.SUCCESS, "已打开系统设置页，请手动确认开关状态")
            } catch (_: Throwable) {
                TaskOutcome(StepStatus.FAILURE, "无法打开系统设置页")
            }
        }
}
