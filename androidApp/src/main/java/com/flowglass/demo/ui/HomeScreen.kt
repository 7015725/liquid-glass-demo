package com.flowglass.demo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import com.flowglass.demo.system.compat.CompatStatus
import com.flowglass.demo.system.compat.DeviceCapabilityProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(state: AppState, onOpenTab: (Int) -> Unit) {
    var i = 0
    HeroCard(state, Modifier.staggerIn(i++))
    QuickOneTaps(state, onOpenTab, Modifier.staggerIn(i++))
    MetricsCard(state, onOpenTab, Modifier.staggerIn(i++))
    CompatHint(state, onOpenTab, Modifier.staggerIn(i++))
    RecentRuns(state, onOpenTab, Modifier.staggerIn(i++))
    if (UiFeatures.SHOW_RUN_MODE) ModeCard(state, Modifier.staggerIn(i++))
}

/** Gentle overview hint only when this device has confirmed incompatible components. */
@Composable
private fun CompatHint(state: AppState, onOpenTab: (Int) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val count = withContext(Dispatchers.IO) {
            runCatching {
                DeviceCapabilityProbe.assessments(ctx)
                    .count { it.status == CompatStatus.UNSUPPORTED }
            }.getOrDefault(0)
        }
        if (count > 0) hint = "$count 项组件本机不兼容 · 设备兼容体检"
    }
    val text = hint ?: return
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("home-compat-hint")
            .pressable(0.98f) {
                state.settingsPage = SettingsPage.DeviceCompat
                onOpenTab(3)
            }
            .padding(horizontal = Compact.PageInset, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Ic.Info, C.WarnText, 16.dp)
        Spacer(Modifier.width(6.dp))
        T(text, Type.Caption, color = C.WarnText, maxLines = 1)
    }
}

@Composable
private fun HeroCard(state: AppState, modifier: Modifier) {
    // Tick once a minute; elapsed time itself comes from the persisted start stamp, so closing
    // the screen no longer freezes or restarts the counter.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.running) {
        while (isActive && state.running) {
            now = System.currentTimeMillis()
            delay(60_000)
        }
    }
    val uptime = when {
        !state.running -> "已暂停"
        state.engineStartedAt <= 0L -> "刚刚启动"
        else -> run {
            val mins = ((now - state.engineStartedAt).coerceAtLeast(0L)) / 60_000
            val days = mins / (24 * 60)
            val hours = (mins / 60) % 24
            when {
                days > 0 && hours == 0L -> "$days 天"
                days > 0 -> "$days 天 $hours 小时"
                mins >= 60 -> "$hours 小时 ${mins % 60} 分钟"
                else -> "${mins} 分钟"
            }
        }
    }
    val enabled = state.autoCmds.count { it.enabled }
    val serviceReady = com.flowglass.demo.system.trigger.TriggerStatus.serviceActive
    val listening = if (state.running && serviceReady)
        com.flowglass.demo.system.trigger.TriggerStatus.listeningRules else 0
    val sources = if (state.running) com.flowglass.demo.system.trigger.TriggerStatus.registeredSources else 0
    val dropped = com.flowglass.demo.system.trigger.TriggerStatus.droppedEvents
    val heroNum = if (state.running && serviceReady) listening else enabled
    val heroUnit = when {
        state.autoCmds.isEmpty() -> "暂无自动指令"
        state.running && serviceReady -> "条自动指令监听中"
        else -> "条自动指令已启用"
    }
    val statusNote = when {
        !state.running -> "自动引擎已暂停"
        state.autoCmds.isEmpty() -> null
        !serviceReady -> "正在连接监听服务"
        else -> null
    }
    val warningText = when {
        !state.running -> null
        dropped > 0 -> "已丢弃 $dropped 个触发事件（队列过载）"
        com.flowglass.demo.system.trigger.TriggerStatus.locationNeedsForeground -> "地点触发需要打开 App 一次"
        else -> null
    }

    PressCard(
        modifier.fillMaxWidth(),
        background = {
            Box(Modifier.matchParentSize()) {
                Blob(
                    C.Primary.copy(alpha = 0.13f),
                    Modifier.size(170.dp).align(Alignment.TopEnd).offset(x = 46.dp, y = 40.dp),
                    seed = 3,
                    active = state.running,
                )
            }
        }
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LineIcon(Ic.Bolt, C.OnSurface, 20.dp)
                Spacer(Modifier.width(8.dp))
                T("自动化引擎", Type.CardTitle, FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                StatusPill(if (state.running) "运行中" else "已暂停", state.running)
            }
            if (warningText != null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.WarnSoft)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LineIcon(Ic.Info, C.WarnText, 16.dp)
                    Spacer(Modifier.width(8.dp))
                    T(warningText, Type.Label, FontWeight.Medium, C.WarnText)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                RollingText(
                    "$heroNum", Type.HeroCompact, FontWeight.Bold,
                    if (state.running) C.OnSurface else C.Muted,
                )
                Spacer(Modifier.width(4.dp))
                T(
                    "/ ${state.autoCmds.size}", Type.Title, color = C.Muted,
                    modifier = Modifier.padding(bottom = 8.dp),
                    tabular = true,
                )
                Spacer(Modifier.width(8.dp))
                T(
                    heroUnit, Type.Body, FontWeight.SemiBold,
                    color = if (state.running) C.OnSurfaceVar else C.Muted,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (statusNote != null) {
                Spacer(Modifier.height(4.dp))
                T(statusNote, Type.Label, color = C.Muted, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    T("运行时长", Type.Caption, color = C.Muted)
                    Spacer(Modifier.height(4.dp))
                    T(uptime, Type.CardTitle, FontWeight.Bold, maxLines = 1, tabular = true)
                }
                Meta("监听源", if (state.running) "$sources 个" else "—", Modifier.weight(1f))
                Meta("一键指令", "${state.oneTaps.size} 条", Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun QuickOneTaps(state: AppState, onOpenTab: (Int) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val picks = state.sorted(auto = false).take(3)
    PressCard(modifier.fillMaxWidth()) {
        Column {
            SectionTitle("常用一键指令") {
                if (picks.isNotEmpty()) {
                    InlineTextAction(
                        text = "全部",
                        icon = Ic.ChevronRight,
                        style = InlineActionStyle.Link,
                    ) { onOpenTab(2) }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (picks.isEmpty()) {
                EmptyState(
                    Ic.Tap, "还没有一键指令",
                    "将常用动作组合为一键指令，随时点按执行。",
                    actionLabel = "去创建", actionTag = "home-onetap-empty-create",
                ) { onOpenTab(2) }
            } else if (picks.size == 1) {
                val cmd = picks.single()
                val exec = state.executing[cmd.id] ?: 0
                val bg by animateColorAsState(
                    when (exec) { 1 -> C.PrimarySoft; 2 -> C.GoodSoft; 3 -> C.BadSoft; else -> C.Tonal },
                    effect(), label = "qBgSingle",
                )
                Row(
                    Modifier.fillMaxWidth().testTag("quick-execute-${cmd.id}")
                        .clip(RoundedRectangle(Corners.Md)).background(bg)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            if (exec == 0) onClick { state.execute(cmd, scope); true } else disabled()
                        }
                        .pressable(0.97f) { if (exec == 0) state.execute(cmd, scope) }
                        .padding(horizontal = Compact.PageInset, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(Compact.IconTile).clip(PolygonShape(M3EShapes.Cookie9)).background(C.Card),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (exec) {
                            1 -> Spinner(C.Primary, 18.dp)
                            2 -> CheckBadge(true, 20.dp)
                            3 -> LineIcon(Ic.Info, C.Bad, 20.dp)
                            else -> CommandGlyph(cmd.iconId, cmd.ic, C.OnSurface, 20.dp)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        T(cmd.title, Type.Body, FontWeight.Bold, if (exec == 3) C.Bad else C.OnSurface, maxLines = 1)
                        Spacer(Modifier.height(2.dp))
                        T(
                            when (exec) { 1 -> "执行中…"; 2 -> "已完成"; 3 -> "失败"; else -> cmd.desc.ifBlank { "轻点立即执行" } },
                            Type.Caption,
                            color = when (exec) { 2 -> C.GoodText; 3 -> C.Bad; else -> C.OnSurfaceVar },
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier.heightIn(min = 34.dp).clip(Capsule())
                            .background(when (exec) { 2 -> C.GoodSoft; 3 -> C.BadSoft; else -> C.Primary })
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (exec == 0) {
                                LineIcon(Ic.Play, C.OnPrimary, 16.dp)
                                Spacer(Modifier.width(4.dp))
                            }
                            T(
                                when (exec) { 1 -> "执行中"; 2 -> "完成"; 3 -> "重试"; else -> "执行" },
                                Type.Caption, FontWeight.SemiBold,
                                when (exec) { 2 -> C.GoodText; 3 -> C.Bad; else -> C.OnPrimary },
                            )
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    picks.forEach { cmd ->
                        val exec = state.executing[cmd.id] ?: 0
                        val bg by animateColorAsState(
                            when (exec) { 1 -> C.PrimarySoft; 2 -> C.GoodSoft; 3 -> C.BadSoft; else -> C.Tonal },
                            effect(), label = "qBg",
                        )
                        Column(
                            Modifier.weight(1f).heightIn(min = 88.dp).testTag("quick-execute-${cmd.id}")
                                .clip(RoundedRectangle(Corners.Md)).background(bg)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    if (exec == 0) onClick { state.execute(cmd, scope); true } else disabled()
                                }
                                .pressable(0.94f) { if (exec == 0) state.execute(cmd, scope) }
                                .padding(10.dp)
                        ) {
                            Box(
                                Modifier.size(Compact.IconTile).clip(PolygonShape(M3EShapes.Cookie9)).background(C.Card),
                                contentAlignment = Alignment.Center
                            ) {
                                when (exec) {
                                    1 -> Spinner(C.Primary, 16.dp)
                                    2 -> CheckBadge(true, 20.dp)
                                    3 -> LineIcon(Ic.Info, C.Bad, 20.dp)
                                    else -> CommandGlyph(cmd.iconId, cmd.ic, C.OnSurface, 20.dp)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            T(
                                cmd.title,
                                Type.BodySm,
                                FontWeight.Bold,
                                when (exec) { 2 -> C.GoodText; 3 -> C.Bad; else -> C.OnSurface },
                                maxLines = 2,
                                lineHeight = LineHeight.Label,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentRuns(state: AppState, onOpenTab: (Int) -> Unit, modifier: Modifier) {
    val backdrop = rememberLayerBackdrop()
    PressCard(modifier.fillMaxWidth().layerBackdrop(backdrop), contentPadding = 0.dp) {
        Column {
            SectionTitle("最近执行", Modifier.padding(start = Compact.PageInset, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
                InlineTextAction(
                    text = "全部记录",
                    icon = Ic.ChevronRight,
                    style = InlineActionStyle.Link,
                ) { state.historyOpen = true }
            }
            val logs = state.logs.take(4)
            if (logs.isEmpty()) {
                EmptyState(
                    Ic.Timer, "还没有执行记录",
                    "运行一条一键指令，或手动测试自动指令后，最近结果会出现在这里。",
                    actionLabel = "去运行一键指令",
                    actionTag = "home-history-empty-action",
                ) { onOpenTab(2) }
            }
            logs.forEachIndexed { i, log ->
                key(log.id) {
                    Column(Modifier.staggerIn(0)) {
                        Row(
                            Modifier.fillMaxWidth().testTag("home-run-${log.id}")
                                .pressable(0.985f) { state.selectedLog = log }
                                .padding(horizontal = Compact.PageInset, vertical = Compact.RowVertical),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(32.dp).clip(Capsule()).background(C.Tonal),
                                contentAlignment = Alignment.Center
                            ) { CommandGlyph(log.iconId, log.ic, C.OnSurfaceVar, 20.dp) }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                T(log.title, Type.Body, FontWeight.SemiBold, maxLines = 1)
                                T("${log.reason} · ${log.time}", Type.Caption, color = C.Muted, lineHeight = LineHeight.Caption)
                                if (!log.ok && log.detail.isNotBlank()) {
                                    T(log.detail, Type.Caption, color = if (log.skipped) C.Muted else C.Bad,
                                        maxLines = 2, lineHeight = LineHeight.Caption)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            when {
                                log.skipped -> BadgePill("跳过", C.OnSurfaceVar, C.Tonal)
                                log.ok -> BadgePill("成功", C.GoodText, C.GoodSoft)
                                else -> BadgePill("失败", C.Bad, C.BadSoft)
                            }
                        }
                        if (i < logs.lastIndex) {
                            Box(Modifier.padding(start = 52.dp, end = Compact.PageInset).fillMaxWidth().height(1.dp).background(C.Divider))
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Meta(label: String, value: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.End) {
        T(label, Type.Caption, color = C.Muted)
        Spacer(Modifier.height(4.dp))
        T(value, Type.CardTitle, FontWeight.Bold, maxLines = 1, tabular = true)
    }
}

@Composable
private fun MetricsCard(state: AppState, onOpenTab: (Int) -> Unit, modifier: Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            now = System.currentTimeMillis()
            delay(60_000)
        }
    }
    val stats = computeRunStats(state.logs, now, zoneId = java.time.ZoneId.systemDefault())
    PressCard(modifier.fillMaxWidth()) {
        Column {
            SectionTitle("执行统计") {
                InlineTextAction(
                    text = "完整日志",
                    icon = Ic.ChevronRight,
                    style = InlineActionStyle.Link,
                ) {
                    state.settingsPage = SettingsPage.Logs
                    onOpenTab(3)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (!stats.hasData) {
                EmptyState(
                    Ic.Gauge, "还没有执行数据",
                    "运行一条指令后，这里会显示今日次数、成功率和最近 24 小时的曲线。",
                )
            } else {
                T("最近 24 小时", Type.Caption, color = C.Muted)
                Spacer(Modifier.height(4.dp))
                Sparkline(
                    LiveSeries(stats.hourly.map { it.toFloat() }, 0f),
                    C.Primary,
                    Modifier.fillMaxWidth().height(56.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    T("24 小时前", Type.Caption, color = C.Muted, modifier = Modifier.weight(1f))
                    T("现在", Type.Caption, color = C.Muted)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatBlock(
                        "今日执行", "${stats.todayCount}", "次",
                        stats.successPercent?.let { "成功率 $it%" } ?: "暂无成功数据",
                        Modifier.weight(1f),
                    )
                    StatBlock(
                        "平均耗时", stats.averageMs?.toString() ?: "—", "ms",
                        "最近 24 小时 ${stats.last24Count} 次",
                        Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatBlock(label: String, value: String, unit: String, hint: String, modifier: Modifier) {
    Column(modifier.clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(10.dp)) {
        T(label, Type.Caption, color = C.OnSurfaceVar)
        Spacer(Modifier.height(4.dp))
        BigValue(value, unit, Type.Title)
        T(hint, Type.Caption, color = C.Muted, lineHeight = LineHeight.Tight)
    }
}

@Composable
private fun ModeCard(state: AppState, modifier: Modifier) {
    PressCard(modifier.fillMaxWidth()) {
        Column {
            SectionTitle("运行模式") {
                AnimatedContent(
                    state.mode,
                    transitionSpec = { fadeIn(effect()) togetherWith fadeOut(effect()) },
                    label = "modeHint"
                ) { T(listOf("轮询 60 秒", "轮询 15 秒", "实时监听")[it], Type.Label, color = C.Muted) }
            }
            Spacer(Modifier.height(14.dp))
            SegmentedSelector(
                listOf(Ic.Leaf to "省电", Ic.Gauge to "均衡", Ic.Rocket to "极速"),
                state.mode
            ) { state.mode = it }
        }
    }
}

