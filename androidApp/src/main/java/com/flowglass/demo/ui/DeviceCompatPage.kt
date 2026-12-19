package com.flowglass.demo.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.compat.CompatStatus
import com.flowglass.demo.system.compat.ComponentCompatAssessment
import com.flowglass.demo.system.compat.DeepProbeResult
import com.flowglass.demo.system.compat.DeviceCapabilityProbe
import com.flowglass.demo.system.compat.DeviceCompatEvaluator
import com.flowglass.demo.system.compat.PassiveDeviceEnv
import com.flowglass.demo.system.compat.SystemProbeCheck
import com.flowglass.engine.BuiltInComponents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class CompatFilter(val label: String, val status: CompatStatus?) {
    ALL("全部", null),
    READY("就绪", CompatStatus.READY),
    DEGRADED("降级", CompatStatus.DEGRADED),
    PERMISSION("待授权", CompatStatus.NEEDS_PERMISSION),
    PRIVILEGE("待解锁", CompatStatus.NEEDS_PRIVILEGE),
    UNSUPPORTED("不兼容", CompatStatus.UNSUPPORTED),
}

private fun CompatStatus.badgeBackground(): androidx.compose.ui.graphics.Color = when (this) {
    CompatStatus.READY -> C.GoodSoft
    CompatStatus.NEEDS_PERMISSION, CompatStatus.DEGRADED -> C.WarnSoft
    CompatStatus.UNSUPPORTED -> C.BadSoft
    CompatStatus.NEEDS_PRIVILEGE, CompatStatus.UNVERIFIED_ROM -> C.Tonal
}

private fun CompatStatus.badgeForeground(): androidx.compose.ui.graphics.Color = when (this) {
    CompatStatus.READY -> C.GoodText
    CompatStatus.NEEDS_PERMISSION, CompatStatus.DEGRADED -> C.WarnText
    CompatStatus.UNSUPPORTED -> C.Bad
    CompatStatus.NEEDS_PRIVILEGE, CompatStatus.UNVERIFIED_ROM -> C.Muted
}

private fun CompatStatus.tone(): androidx.compose.ui.graphics.Color = when (this) {
    CompatStatus.READY -> C.GoodText
    CompatStatus.NEEDS_PERMISSION -> C.WarnText
    CompatStatus.NEEDS_PRIVILEGE -> C.Muted
    CompatStatus.DEGRADED -> C.WarnText
    CompatStatus.UNSUPPORTED -> C.Bad
    CompatStatus.UNVERIFIED_ROM -> C.Muted
}

private fun kindLabel(kind: String): String = when (kind.uppercase()) {
    "TRIGGER" -> "触发器"
    "CONDITION" -> "条件"
    "ACTION" -> "动作"
    else -> "组件"
}

private fun probeIcon(category: String): Ic = when {
    "图形" in category -> Ic.Image
    "系统设置" in category -> Ic.Settings
    "无障碍" in category -> Ic.Accessibility
    "通知" in category -> Ic.Bell
    "Root" in category -> Ic.Key
    "保活" in category || "退因" in category -> Ic.Battery
    else -> Ic.Info
}

private fun hookSummary(env: PassiveDeviceEnv): String {
    val candidates = env.candidateCounts
    val zero = candidates.count { it.value == 0 }
    return buildString {
        append("系统框架：")
        append(
            when {
                env.systemHookLoaded -> "已加载（可用族 ${Integer.bitCount(env.systemHookFamilies)} 个）"
                env.lsposedActive -> "模块已激活，系统钩子未接入"
                else -> "未检测到"
            },
        )
        append(" · SystemUI：")
        append(if (env.systemUiLoaded) "已连接（${Integer.bitCount(env.systemUiFamilies)} 族）" else "未连接")
        if (candidates.isNotEmpty()) {
            append(" · 候选 ${candidates.size} 项")
            if (zero > 0) append("（hooks=0 共 $zero 项）")
        }
        append(" · 桥接：")
        append(if (env.bridgeType == "classic") "Classic" else "API 102")
    }
}

private fun hardwareSummary(env: PassiveDeviceEnv): String {
    val missing = com.flowglass.demo.system.compat.HardwareFeature.entries
        .filterNot { env.hardware.supports(it) }
        .map { it.label }
    return if (missing.isEmpty()) "NFC、闪光灯、电话、蓝牙、麦克风、定位、振动、生物识别、TTS 均可用"
    else "缺失：${missing.joinToString("、")}"
}

/**
 * Flat full-width compatibility health page: summary/report, system checks, and the six-state
 * component support list. No popups on entry and no write operations; deep probing is explicit.
 */
@Composable
internal fun DeviceCompatPage(state: AppState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var env by remember { mutableStateOf<PassiveDeviceEnv?>(null) }
    var deepProbe by remember { mutableStateOf<DeepProbeResult?>(null) }
    var assessments by remember { mutableStateOf<List<ComponentCompatAssessment>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var probeRunning by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(CompatFilter.ALL) }
    val registry = remember { BuiltInComponents.registry() }

    fun evaluate(base: PassiveDeviceEnv, probe: DeepProbeResult?) {
        assessments = DeviceCompatEvaluator.evaluateAll(
            components = registry.all(),
            env = base,
            deepProbe = probe,
            evidence = base.evidence,
        )
    }

    LaunchedEffect(Unit) {
        val loaded = runCatching { DeviceCapabilityProbe.collectPassiveRefreshed(ctx) }.getOrNull()
        if (loaded != null) {
            env = loaded
            evaluate(loaded, deepProbe)
        }
        loading = false
    }

    val jsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val written = runCatching {
                    val json = withContext(Dispatchers.IO) {
                        DeviceCapabilityProbe.reportJson(ctx, deepProbe)
                    }
                    withContext(Dispatchers.IO) {
                        ctx.contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(json.toByteArray(Charsets.UTF_8))
                        } ?: error("无法写入目标文件")
                    }
                }.isSuccess
                AppFeedback.show(if (written) "已导出 JSON 体检报告" else "导出失败，请重试")
            }
        }
    }

    fun copyMarkdown() {
        scope.launch {
            val text = runCatching {
                withContext(Dispatchers.IO) { DeviceCapabilityProbe.reportMarkdown(ctx, deepProbe) }
            }.getOrNull()
            if (text == null) {
                AppFeedback.show("生成报告失败，请重试")
                return@launch
            }
            val copied = runCatching {
                val manager = ctx.getSystemService(ClipboardManager::class.java)
                manager?.setPrimaryClip(ClipData.newPlainText("Flowglass 兼容体检报告", text))
            }.isSuccess
            AppFeedback.show(if (copied) "已复制 Markdown 报告" else "复制失败，请重试")
        }
    }

    fun runDeepProbe() {
        if (probeRunning) return
        probeRunning = true
        scope.launch {
            val result = runCatching { DeviceCapabilityProbe.runDeepProbe(ctx) }.getOrNull()
            deepProbe = result
            val base = env ?: runCatching { DeviceCapabilityProbe.collectPassive(ctx) }.getOrNull()
            if (base != null) {
                env = base
                evaluate(base, result)
            }
            probeRunning = false
            AppFeedback.show(if (result?.completed == true) "只读深度体检完成" else "深度体检未完成，可重试")
        }
    }

    val currentEnv = env
    val summary = when {
        loading -> "正在检查…"
        assessments.isNotEmpty() -> DeviceCompatEvaluator.summarize(assessments)
        else -> "暂无评估结果"
    }
    val activeFilter = filter
    val orderedComponents = remember(assessments, activeFilter) {
        assessments
            .filter { activeFilter.status == null || it.status == activeFilter.status }
            .sortedWith(
                compareBy<ComponentCompatAssessment>(
                    { kindOrder(it.kind) },
                    { it.category },
                    { it.typeId },
                ),
            )
    }
    var section = 0

    Column(Modifier.fillMaxWidth().testTag("device-compat-page")) {
        GroupTitle("体检与报告", section++)
        GroupCard(section++) { _ ->
            ListRow(
                Row1(
                    Ic.Shield,
                    "本机兼容摘要",
                    summary,
                    sub = if (currentEnv == null) {
                        "正在采集设备与执行层状态"
                    } else {
                        "Android ${currentEnv.sdkInt} · ${currentEnv.romFamily.ifBlank { "标准 Android" }} · " +
                            "渲染：${currentEnv.renderTier.ifBlank { "标准" }}"
                    },
                    valueColor = if ((assessments.count { it.status == CompatStatus.UNSUPPORTED }) > 0) C.Bad else C.GoodText,
                ),
                divider = true,
            )
            ListRow(
                Row1(
                    Ic.Search,
                    "运行只读深度体检",
                    when {
                        probeRunning -> "体检中…"
                        deepProbe?.completed == true -> "已完成"
                        else -> "未运行"
                    },
                    sub = "只读检查 AGSL、OEM 设置页、无障碍活体、Root 只读命令与强杀退因；15 秒上限",
                    onClick = { runDeepProbe() },
                ),
                divider = true,
            ) {
                StatusPillButton(
                    text = if (probeRunning) "体检中…" else "运行",
                    primary = true,
                    enabled = !probeRunning,
                ) { runDeepProbe() }
            }
            ListRow(
                Row1(
                    Ic.Copy,
                    "复制 Markdown 报告",
                    sub = "脱敏文本，包含摘要、不兼容与降级清单",
                    onClick = { copyMarkdown() },
                ),
                divider = true,
            )
            ListRow(
                Row1(
                    Ic.Share,
                    "导出 JSON 报告",
                    sub = "保存脱敏兼容档案，可附到问题反馈中",
                    onClick = { jsonLauncher.launch("flowglass-compat-report.json") },
                ),
                divider = false,
            )
        }

        section++
        GroupTitle("系统能力与 Hook 命中", section++)
        GroupCard(section++) { _ ->
            if (currentEnv != null) {
                ListRow(
                    Row1(
                        Ic.Layers,
                        "执行层级",
                        "Root ${if (currentEnv.rootReady) "已授权" else if (currentEnv.rootSuFound) "待授权" else "未检测到"} · " +
                            "LSPosed ${if (currentEnv.lsposedActive) "已激活" else "未激活"}",
                        sub = hookSummary(currentEnv),
                        valueColor = if (currentEnv.rootReady || currentEnv.lsposedActive) C.GoodText else C.Muted,
                    ),
                    divider = true,
                )
                ListRow(
                    Row1(
                        Ic.Wifi,
                        "硬件与系统服务",
                        if (hardwareSummary(currentEnv).startsWith("缺失")) "有缺失" else "全部可用",
                        sub = hardwareSummary(currentEnv),
                        valueColor = if (hardwareSummary(currentEnv).startsWith("缺失")) C.WarnText else C.GoodText,
                    ),
                    divider = deepProbe?.checks?.isNotEmpty() == true,
                )
            }
            val checks = deepProbe?.checks.orEmpty()
            if (checks.isEmpty()) {
                ListRow(
                    Row1(
                        Ic.Info,
                        "深度体检结果",
                        if (probeRunning) "体检中…" else "未运行",
                        sub = "运行一次只读体检后显示 AGSL、OEM 设置页、无障碍与 Root 只读服务结果",
                    ),
                    divider = false,
                )
            } else {
                checks.forEachIndexed { index, check ->
                    if (check.id == "shizuku.privileged_service" &&
                        check.status == CompatStatus.NEEDS_PERMISSION
                    ) {
                        ListRow(
                            Row1(
                                Ic.Key,
                                check.title,
                                "${check.summary}（点此请求授权）",
                                sub = check.detail,
                                valueColor = C.WarnText,
                                onClick = {
                                    runCatching {
                                        com.flowglass.demo.system.privileged.PrivilegedDaemons.requestShizukuPermission()
                                    }
                                    AppFeedback.show("已请求 Shizuku 授权；允许后请重新运行只读深度体检")
                                },
                            ),
                            divider = index < checks.lastIndex,
                        )
                    } else {
                        ProbeCheckRow(check, divider = index < checks.lastIndex)
                    }
                }
            }
        }

        section++
        GroupTitle("组件支持度清单", section++)
        GroupCard(section++) { _ ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Compact.PageInset, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChips(
                    items = CompatFilter.entries.map { it.label },
                    selected = CompatFilter.entries.indexOf(activeFilter),
                    onSelect = { index -> filter = CompatFilter.entries[index] },
                    tags = CompatFilter.entries.map { "compat-filter-${it.name}" },
                )
                val activeCount = orderedComponents.size
                val total = assessments.size
                T(
                    if (activeFilter == CompatFilter.ALL) {
                        "全部组件：$total 项"
                    } else {
                        "${activeFilter.label}：$activeCount 项（共 $total 项）"
                    },
                    Type.Caption,
                    color = C.Muted,
                )
            }
            var lastKind = ""
            if (!loading && orderedComponents.isEmpty()) {
                ListRow(
                    Row1(
                        Ic.Check,
                        "当前筛选下没有组件",
                        sub = if (activeFilter == CompatFilter.UNSUPPORTED) {
                            "本机没有检测到不兼容的触发器、条件或动作"
                        } else {
                            "当前筛选为「${activeFilter.label}」，切换到「全部」查看完整清单"
                        },
                    ),
                    divider = false,
                )
            }
            orderedComponents.forEachIndexed { index, item ->
                if (item.kind != lastKind) {
                    lastKind = item.kind
                    T(
                        kindLabel(item.kind),
                        Type.Label,
                        FontWeight.SemiBold,
                        C.OnSurfaceVar,
                        Modifier.padding(
                            start = Compact.PageInset,
                            end = Compact.PageInset,
                            top = 12.dp,
                            bottom = 4.dp,
                        ),
                    )
                }
                val needsPermission = item.status == CompatStatus.NEEDS_PERMISSION
                val needsPrivilege = item.status == CompatStatus.NEEDS_PRIVILEGE
                val row = Row1(
                    ic = componentIcon(item),
                    label = item.name,
                    value = item.status.label,
                    sub = buildString {
                        append(item.category)
                        append(" · ")
                        append(item.summary)
                        // READY rows stay scannable; keep repair guidance only when attention is needed.
                        if (item.status != CompatStatus.READY && item.detail.isNotBlank() && item.detail != item.summary) {
                            append(" · ")
                            append(item.detail)
                        }
                    },
                    valueColor = item.status.tone(),
                    onClick = when {
                        needsPermission -> { { state.settingsPage = SettingsPage.Permissions } }
                        needsPrivilege -> { { state.settingsPage = SettingsPage.Privileged } }
                        else -> null
                    },
                )
                val divider = index < orderedComponents.lastIndex
                when {
                    needsPermission -> ListRow(row, divider) {
                        StatusPillButton("去授权", false) {
                            state.settingsPage = SettingsPage.Permissions
                        }
                    }
                    needsPrivilege -> ListRow(row, divider) {
                        StatusPillButton("查看 Root 与 LSPosed", false) {
                            state.settingsPage = SettingsPage.Privileged
                        }
                    }
                    else -> ListRow(row, divider)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(
                start = Compact.PageInset,
                end = Compact.PageInset,
                top = 10.dp,
                bottom = 24.dp,
            ),
            verticalAlignment = Alignment.Top,
        ) {
            T(
                "只读体检不会修改系统开关，也不会主动申请 Root；失败记录按系统指纹与版本隔离，OTA 或应用更新后自动重检。",
                Type.Caption,
                color = C.Muted,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun kindOrder(kind: String): Int = when (kind.uppercase()) {
    "TRIGGER" -> 0
    "CONDITION" -> 1
    "ACTION" -> 2
    else -> 3
}

private fun componentIcon(item: ComponentCompatAssessment): Ic = when {
    item.status == CompatStatus.UNSUPPORTED -> Ic.Close
    item.status == CompatStatus.NEEDS_PERMISSION -> Ic.Lock
    item.status == CompatStatus.NEEDS_PRIVILEGE -> Ic.Key
    item.status == CompatStatus.DEGRADED -> Ic.Info
    item.status == CompatStatus.UNVERIFIED_ROM -> Ic.Search
    item.kind.uppercase() == "TRIGGER" -> Ic.Bolt
    item.kind.uppercase() == "CONDITION" -> Ic.Shield
    else -> Ic.Play
}

internal data class ProbeDetailParts(
    val description: String,
    val diagnostic: String,
)

/** Splits the user-facing explanation from the long machine diagnostic appended by the probe. */
internal fun splitProbeDetail(detail: String): ProbeDetailParts {
    val marker = " 诊断："
    val index = detail.indexOf(marker)
    if (index < 0) return ProbeDetailParts(detail.trim(), "")
    return ProbeDetailParts(
        description = detail.substring(0, index).trim(),
        diagnostic = detail.substring(index + marker.length).trim(),
    )
}

/** Adds line breaks before known diagnostic fields so the log stays scannable inside the scroll box. */
internal fun formatDiagnostic(diag: String): String {
    if (diag.isBlank()) return ""
    val fields = listOf(
        "raw=", "componentState=", "live=", "attempts=", "waited=",
        "error=", "repair=", "log=",
    )
    var out = diag
    fields.forEach { field ->
        out = out.replace(" $field", "\n$field")
    }
    return out.trim()
}

@Composable
private fun StatusBadge(status: CompatStatus) {
    Row(
        Modifier
            .clip(RoundedCornerShape(Corners.Md))
            .background(status.badgeBackground())
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(
            status.label,
            Type.Caption,
            FontWeight.SemiBold,
            status.badgeForeground(),
            maxLines = 1,
        )
    }
}

@Composable
private fun ProbeCheckRow(check: SystemProbeCheck, divider: Boolean) {
    val parts = remember(check.detail) { splitProbeDetail(check.detail) }
    val diagnostic = remember(parts.diagnostic) { formatDiagnostic(parts.diagnostic) }
    var expanded by rememberSaveable(check.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(
                horizontal = Compact.PageInset,
                vertical = Compact.RowVertical,
            ),
            verticalAlignment = Alignment.Top,
        ) {
            Spacer(Modifier.width(2.dp))
            LineIcon(probeIcon(check.category), C.OnSurfaceVar, 20.dp)
            Spacer(Modifier.width(Compact.RowIconGap))
            Column(Modifier.weight(1f)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    T(
                        check.title,
                        Type.Body,
                        FontWeight.SemiBold,
                        C.OnSurface,
                        Modifier.weight(1f),
                    )
                    StatusBadge(check.status)
                }
                if (check.summary.isNotBlank()) {
                    T(
                        check.summary,
                        Type.BodySm,
                        color = C.OnSurfaceVar,
                        modifier = Modifier.padding(top = 3.dp),
                        lineHeight = Type.Section,
                    )
                }
                if (parts.description.isNotBlank()) {
                    T(
                        parts.description,
                        Type.Caption,
                        color = C.Muted,
                        modifier = Modifier.padding(top = 3.dp),
                        lineHeight = Type.Section,
                    )
                }
                if (diagnostic.isNotBlank()) {
                    Row(
                        Modifier
                            .padding(top = 6.dp)
                            .pressable(0.98f) { expanded = !expanded },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        T(
                            if (expanded) "收起诊断详情" else "查看诊断详情",
                            Type.Caption,
                            FontWeight.Medium,
                            C.Primary,
                        )
                        Spacer(Modifier.width(2.dp))
                        LineIcon(Ic.ChevronRight, C.Muted, 16.dp)
                    }
                    if (expanded) {
                        SelectionContainer {
                            BasicText(
                                text = diagnostic,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .heightIn(max = 220.dp)
                                    .clip(RoundedCornerShape(Corners.Md))
                                    .background(C.Tonal)
                                    .verticalScroll(rememberScrollState())
                                    .padding(10.dp),
                                style = TextStyle(
                                    color = C.OnSurfaceVar,
                                    fontSize = Type.Caption,
                                    lineHeight = Type.Section,
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                        }
                    }
                }
            }
        }
        if (divider) {
            Box(
                Modifier
                    .padding(start = Compact.DividerStart, end = Compact.PageInset)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(C.Divider),
            )
        }
    }
}
