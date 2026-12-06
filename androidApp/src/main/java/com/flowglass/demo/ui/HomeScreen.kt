package com.flowglass.demo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowglass.demo.liquid.LiquidToggle
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun HomeScreen(state: AppState, onOpenTab: (Int) -> Unit) {
    var i = 0
    HeroCard(state, Modifier.staggerIn(i++))
    QuickOneTaps(state, onOpenTab, Modifier.staggerIn(i++))
    MetricsCard(state, onOpenTab, Modifier.staggerIn(i++))
    RecentRuns(state, onOpenTab, Modifier.staggerIn(i++))
    if (UiFeatures.SHOW_RUN_MODE) ModeCard(state, Modifier.staggerIn(i++))
}

@OptIn(ExperimentalLayoutApi::class)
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
    val listening = if (state.running && com.flowglass.demo.system.trigger.TriggerStatus.serviceActive)
        com.flowglass.demo.system.trigger.TriggerStatus.listeningRules else 0
    val sources = com.flowglass.demo.system.trigger.TriggerStatus.registeredSources
    val dropped = com.flowglass.demo.system.trigger.TriggerStatus.droppedEvents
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
                T("自动化引擎", Type.Section, FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                StatusPill(if (state.running) "运行中" else "已暂停", state.running)
            }
            if (warningText != null) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.WarnSoft)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LineIcon(Ic.Info, C.WarnText, 16.dp)
                    Spacer(Modifier.width(8.dp))
                    T(warningText, Type.Caption, FontWeight.Medium, C.WarnText, lineHeight = 17.sp)
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).clip(PolygonShape(M3EShapes.Clover4)).background(C.PrimarySoft),
                            contentAlignment = Alignment.Center
                        ) { LineIcon(Ic.Grid, C.Primary, 20.dp) }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            T("自动指令", Type.BodySm, FontWeight.SemiBold)
                            T(
                                when {
                                    !state.running -> if (enabled > 0) "已启用 $enabled 条 · 引擎已暂停" else "引擎已暂停"
                                    sources > 0 -> "正在监听 $listening 条 · $sources 个监听源"
                                    else -> "正在监听 $listening 条自动指令"
                                },
                                Type.Caption, color = C.Muted, lineHeight = 17.sp,
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        val heroNum = if (state.running) listening else enabled
                        RollingText("$heroNum", Type.Hero, FontWeight.Bold, if (state.running) C.OnSurface else C.Muted)
                        Spacer(Modifier.width(4.dp))
                        T("/ ${state.autoCmds.size}", Type.Title, color = C.Muted, modifier = Modifier.padding(bottom = 8.dp))
                        Spacer(Modifier.width(6.dp))
                        T(
                            if (state.running) "监听中" else "已启用",
                            Type.Caption, color = C.Muted, modifier = Modifier.padding(bottom = 9.dp),
                        )
                    }
                    if (UiFeatures.SHOW_RUN_MODE) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TonalChip(listOf("省电", "均衡", "极速")[state.mode])
                        }
                    }
                }
                val homeContext = androidx.compose.ui.platform.LocalContext.current
                ScallopButton(state.running, {
                    state.setEngineRunning(!state.running)
                    com.flowglass.demo.system.EngineDiagnostics.recordEngineSwitch(
                        homeContext, state.running,
                    )
                    // The switch must survive a reboot even if the process dies right after the
                    // tap; the ordinary save is debounced by 500ms.
                    AppRuntime.of(homeContext).requestSave { state.snapshot() }
                })
            }
            Spacer(Modifier.height(18.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
            Spacer(Modifier.height(14.dp))
            Row {
                Column(Modifier.weight(1f)) {
                    T("运行时长", Type.Caption, color = C.Muted)
                    Spacer(Modifier.height(2.dp))
                    T(uptime, Type.CardTitle, FontWeight.Bold, maxLines = 2, lineHeight = 22.sp)
                }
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
                Row(
                    Modifier.clip(Capsule()).pressable(0.96f) { onOpenTab(2) }.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T("全部", Type.Label, FontWeight.Medium, C.Primary)
                    LineIcon(Ic.ChevronRight, C.Primary, 16.dp)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (picks.isEmpty()) {
                EmptyState(
                    Ic.Tap, "还没有常用一键指令",
                    "把常用动作收进一条指令，就能在这里点一下执行。",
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
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(42.dp).clip(PolygonShape(M3EShapes.Cookie9)).background(C.Card),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (exec) {
                            1 -> Spinner(C.Primary, 18.dp)
                            2 -> CheckBadge(true, 20.dp)
                            3 -> LineIcon(Ic.Info, C.Bad, 20.dp)
                            else -> CommandGlyph(cmd.iconId, cmd.ic, C.OnSurface, 20.dp)
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        T(cmd.title, Type.Body, FontWeight.Bold, if (exec == 3) C.Bad else C.OnSurface, maxLines = 1)
                        Spacer(Modifier.height(2.dp))
                        T(
                            when (exec) { 1 -> "执行中…"; 2 -> "已完成"; 3 -> "失败"; else -> cmd.desc.ifBlank { "轻点立即执行" } },
                            Type.Caption,
                            color = when (exec) { 2 -> C.GoodText; 3 -> C.Bad; else -> C.Muted },
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        Modifier.height(34.dp).clip(Capsule())
                            .background(when (exec) { 2 -> C.GoodSoft; 3 -> C.BadSoft; else -> C.Primary })
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (exec == 0) {
                                LineIcon(Ic.Play, C.OnPrimary, 13.dp)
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
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    picks.forEach { cmd ->
                        val exec = state.executing[cmd.id] ?: 0
                        val bg by animateColorAsState(
                            when (exec) { 1 -> C.PrimarySoft; 2 -> C.GoodSoft; 3 -> C.BadSoft; else -> C.Tonal },
                            effect(), label = "qBg",
                        )
                        Column(
                            Modifier.weight(1f).height(112.dp).testTag("quick-execute-${cmd.id}")
                                .clip(RoundedRectangle(Corners.Md)).background(bg)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    if (exec == 0) onClick { state.execute(cmd, scope); true } else disabled()
                                }
                                .pressable(0.94f) { if (exec == 0) state.execute(cmd, scope) }
                                .padding(12.dp)
                        ) {
                            Box(
                                Modifier.size(34.dp).clip(PolygonShape(M3EShapes.Cookie9)).background(C.Card),
                                contentAlignment = Alignment.Center
                            ) {
                                when (exec) {
                                    1 -> Spinner(C.Primary, 16.dp)
                                    2 -> CheckBadge(true, 18.dp)
                                    3 -> LineIcon(Ic.Info, C.Bad, 18.dp)
                                    else -> CommandGlyph(cmd.iconId, cmd.ic, C.OnSurface, 18.dp)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            T(cmd.title, Type.BodySm, FontWeight.Bold, if (exec == 3) C.Bad else C.OnSurface, maxLines = 1)
                            T(
                                when (exec) { 1 -> "执行中…"; 2 -> "已完成"; 3 -> "失败"; else -> "轻点执行" },
                                Type.Caption, color = when (exec) { 2 -> C.GoodText; 3 -> C.Bad; else -> C.Muted }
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
    var selectedLog by remember { mutableStateOf<RunLog?>(null) }
    val backdrop = rememberLayerBackdrop()
    PressCard(modifier.fillMaxWidth().layerBackdrop(backdrop), contentPadding = 0.dp) {
        Column {
            SectionTitle("最近执行", Modifier.padding(start = 20.dp, end = 14.dp, top = 20.dp, bottom = 6.dp)) {
                Row(Modifier.clip(Capsule()).pressable(0.96f) { state.historyOpen = true }.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    T("全部记录", Type.Label, FontWeight.Medium, C.Primary)
                    LineIcon(Ic.ChevronRight, C.Primary, 16.dp)
                }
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
                                .pressable(0.985f) { selectedLog = log }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(36.dp).clip(Capsule()).background(C.Tonal),
                                contentAlignment = Alignment.Center
                            ) { CommandGlyph(log.iconId, log.ic, C.OnSurfaceVar, 18.dp) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                T(log.title, Type.Body, FontWeight.SemiBold, maxLines = 1)
                                T("${log.reason} · ${log.time}", Type.Caption, color = C.Muted, lineHeight = 17.sp)
                                if (!log.ok && log.detail.isNotBlank()) {
                                    T(log.detail, Type.Caption, color = if (log.skipped) C.Muted else C.Bad,
                                        maxLines = 2, lineHeight = 17.sp)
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
                            Box(Modifier.padding(start = 68.dp, end = 20.dp).fillMaxWidth().height(1.dp).background(C.Divider))
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
    selectedLog?.let { log -> RunLogPanel(log, backdrop) { selectedLog = null } }
}

@Composable
private fun Meta(label: String, value: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.End) {
        T(label, Type.Caption, color = C.Muted)
        Spacer(Modifier.height(2.dp))
        T(value, Type.CardTitle, FontWeight.Bold, maxLines = 1)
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
                Row(
                    Modifier
                        .clip(Capsule())
                        .semantics(mergeDescendants = true) {}
                        .pressable(0.96f) {
                            state.settingsPage = SettingsPage.Logs
                            onOpenTab(3)
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T("完整日志", Type.Label, FontWeight.Medium, C.Primary)
                    LineIcon(Ic.ChevronRight, C.Primary, 16.dp)
                }
            }
            Spacer(Modifier.height(14.dp))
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
                    Modifier.fillMaxWidth().height(72.dp),
                )
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    T("24 小时前", Type.Caption, color = C.Muted, modifier = Modifier.weight(1f))
                    T("现在", Type.Caption, color = C.Muted)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
    Column(modifier.clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(14.dp)) {
        T(label, Type.Caption, color = C.OnSurfaceVar)
        Spacer(Modifier.height(6.dp))
        BigValue(value, unit, 30.sp)
        T(hint, Type.Caption, color = C.Muted, lineHeight = 16.sp)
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

