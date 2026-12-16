package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.label
import com.kyant.shapes.RoundedRectangle

/**
 * One execution log as a full-screen page. It is rendered at the app root rather than in a
 * Dialog so the page always fills the window, including under a status bar or navigation bar.
 */
@Composable
internal fun RunLogPanel(log: RunLog, onClose: () -> Unit) {
    BackHandler { onClose() }
    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("run-log-page")
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        DetailTopBar(
            onBack = onClose,
            modifier = Modifier.padding(
                start = TopBarPageInset, end = TopBarPageInset, top = TopBarPageInset,
            ),
            title = { T("执行日志", Type.Title, FontWeight.Bold, maxLines = 1) },
        )
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Compact.PageInset),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            T(log.title, Type.Section, FontWeight.Bold)
            T("${log.reason} · ${log.time}", Type.Caption, color = C.Muted)
            if (log.skipped) {
                T("跳过原因", Type.BodySm, FontWeight.SemiBold, C.OnSurfaceVar)
                T(log.detail.ifBlank { "条件不满足" }, Type.Label, color = C.OnSurfaceVar)
            } else if (!log.ok) {
                T("失败原因", Type.BodySm, FontWeight.SemiBold, C.Bad)
                T(log.detail.ifBlank { "未提供失败详情" }, Type.Label, color = C.Bad)
            } else if (log.detail.isNotBlank()) {
                T(log.detail, Type.Label, color = C.OnSurfaceVar)
            }
            if (log.steps.isEmpty()) {
                T("暂无步骤记录", Type.Label, color = C.Muted)
            }
            log.steps.forEachIndexed { index, step ->
                val (status, color) = when (step.status) {
                    StepStatus.SUCCESS -> "成功" to C.GoodText
                    StepStatus.FAILURE -> "失败" to C.Bad
                    StepStatus.SKIPPED -> "跳过" to C.Muted
                }
                Column(Modifier.fillMaxWidth().testTag("run-log-step-$index").staggerIn(index.coerceAtMost(8))
                    .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        T("${index + 1}. ${step.name}", Type.BodySm, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        T(status, Type.Caption, FontWeight.SemiBold, color)
                    }
                    T(step.detail, Type.Label, color = C.OnSurfaceVar)
                    if (step.status == StepStatus.FAILURE) {
                        failureFixHint(step.detail)?.let { fixHint ->
                            T("排查建议：$fixHint", Type.Caption, color = C.WarnText)
                        }
                    }
                    T("层：${step.layer?.label() ?: "未记录"} · 耗时 ${step.durationMs} ms", Type.Caption, color = C.Muted)
                }
            }
        }
    }
}

/** Maps common runtime error messages to concise, actionable remediation hints. */
internal fun failureFixHint(detail: String): String? {
    val text = detail.lowercase()
    return when {
        "无障碍" in detail || "accessibility" in text ->
            "请前往「设置 → 权限声明管理 / 无障碍管理」开启流光无障碍服务。"
        "悬浮窗" in detail || "system_alert_window" in text || "overlay" in text ->
            "请在系统设置中授予流光「显示在其他应用上层（悬浮窗）」权限。"
        "root" in text || "su " in text || "权限不足" in detail ->
            "此动作当前走 Root 层或需要高权限，请在「设置 → Root 激活」确认授权。"
        "通知使用权" in detail || "通知监听" in detail ->
            "请在「设置 → 权限声明管理」中开启流光的通知使用权。"
        "修改系统设置" in detail || "write_settings" in text ->
            "请在「设置 → 权限声明管理」授予「修改系统设置」权限。"
        "勿扰" in detail || "notification_policy" in text ->
            "请在「设置 → 权限声明管理」授予「勿扰模式访问」权限。"
        "精确闹钟" in detail || "exact_alarm" in text ->
            "请在系统应用设置中允许流光「闹钟和提醒」。"
        "生物识别" in detail || "biometric" in text ->
            "请确认设备已录入指纹或面容，并允许流光在后台弹出验证通知。"
        "后台" in detail || "background" in text || "bal" in text ->
            "Android 14+ 限制后台直接拉起页面，请授予悬浮窗权限或在系统电池设置中允许后台弹窗。"
        "短信" in detail || "send_sms" in text ->
            "请在「设置 → 权限声明管理」授予短信权限，或先通过短信草稿确认发送。"
        "定位" in detail || "location" in text ->
            "请在系统设置中开启位置信息开关，并授予流光定位权限。"
        "录音" in detail || "record_audio" in text ->
            "请授予流光麦克风（录音）权限后再重试。"
        else -> null
    }
}
