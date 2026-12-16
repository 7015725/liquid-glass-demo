package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.label
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

private val HistoryFilters = listOf("全部", "成功", "失败", "跳过")

/**
 * Full execution history, opened from the home "最近执行" card. The compact card only shows the
 * newest few records; this page keeps filters and per-step detail without nesting a second dialog.
 * It is a real page rather than a 78%-height sheet so long histories never end under a clipped
 * sheet edge.
 */
@Composable
internal fun HistoryPanel(state: AppState, onClose: () -> Unit) {
    var filter by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    val all = state.logs
    val list = when (filter) {
        1 -> all.filter { it.ok && !it.skipped }
        2 -> all.filter { !it.ok && !it.skipped }
        3 -> all.filter { it.skipped }
        else -> all
    }
    val okCount = all.count { it.ok && !it.skipped }
    val failed = all.count { !it.ok && !it.skipped }
    val skipped = all.count { it.skipped }

    BackHandler { onClose() }
    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("history-page")
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        DetailTopBar(
            onBack = onClose,
            modifier = Modifier.padding(
                start = TopBarPageInset, end = TopBarPageInset, top = TopBarPageInset,
            ),
            title = { T("执行记录", Type.Title, FontWeight.Bold, maxLines = 1) },
        )
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Compact.PageInset),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth().testTag("history-panel"), verticalAlignment = Alignment.CenterVertically) {
                T("共 ${all.size} 条", Type.Label, FontWeight.Medium, C.OnSurfaceVar)
                Spacer(Modifier.weight(1f))
                T("成功 $okCount · 失败 $failed · 跳过 $skipped", Type.Caption, color = C.Muted)
            }
            val runningNow = state.executing.keys.filter { state.activeExecutionCount(it) > 0 }
            if (runningNow.isNotEmpty()) {
                T("正在运行", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
                runningNow.forEach { id ->
                    state.find(id)?.let { command ->
                        Row(Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            T(command.title, Type.BodySm, FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1)
                            BadgePill("运行中", C.Primary, C.PrimarySoft)
                            Spacer(Modifier.width(8.dp))
                            EditorPill("停止", "停止${command.title}") { state.stopExecution(id) }
                        }
                    }
                }
            }
            FilterChips(HistoryFilters, filter, { filter = it }, Modifier.testTag("history-filters"))
            if (list.isEmpty()) {
                EmptyState(
                    if (filter == 0) Ic.Timer else Ic.Search,
                    if (filter == 0) "还没有执行记录" else "没有${HistoryFilters[filter]}记录",
                    if (filter == 0) "运行一条一键指令或手动测试自动指令后，这里会按时间记录每一步的结果。"
                    else "切换到「全部」可以查看其它记录。",
                    modifier = Modifier.testTag("history-empty"),
                )
            } else {
                list.forEach { log -> HistoryRow(log, expanded == log.id) { expanded = if (expanded == log.id) null else log.id } }
            }
        }
    }
}

@Composable
private fun HistoryRow(log: RunLog, open: Boolean, onToggle: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag("history-row-${log.id}")
            .clip(RoundedRectangle(Corners.Md)).background(C.Card)
            .editorAction("${if (open) "收起" else "展开"}执行记录：${log.title}") { onToggle() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(log.title, Type.Body, FontWeight.SemiBold, maxLines = 1)
                T("${log.reason} · ${log.time}", Type.Caption, color = C.Muted, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            when {
                log.skipped -> BadgePill("跳过", C.OnSurfaceVar, C.Tonal)
                log.ok -> BadgePill("成功", C.GoodText, C.GoodSoft)
                else -> BadgePill("失败", C.Bad, C.BadSoft)
            }
        }
        if (!log.ok && !log.skipped && log.detail.isNotBlank()) {
            T(log.detail, Type.Caption, color = C.Bad, maxLines = if (open) Int.MAX_VALUE else 2, lineHeight = LineHeight.Label)
        }
        if (log.skipped && log.detail.isNotBlank()) {
            T(log.detail, Type.Caption, color = C.OnSurfaceVar, maxLines = if (open) Int.MAX_VALUE else 2, lineHeight = LineHeight.Label)
        }
        if (open) {
            if (log.steps.isEmpty()) {
                T("没有步骤记录", Type.Caption, color = C.Muted)
            } else {
                log.steps.forEachIndexed { index, step ->
                    Row(Modifier.fillMaxWidth().testTag("history-step-$index"), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(3.dp).height(26.dp).clip(Capsule()).background(
                            when (step.status) {
                                StepStatus.SUCCESS -> C.Good
                                StepStatus.FAILURE -> C.Bad
                                StepStatus.SKIPPED -> C.Muted
                            }
                        ).padding(0.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            T("${index + 1}. ${step.name}", Type.Label, FontWeight.Medium, C.OnSurface, maxLines = 1)
                            T(step.detail, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Caption)
                        }
                        Spacer(Modifier.width(8.dp))
                        T("${step.layer?.label() ?: "未记录"} · ${step.durationMs} ms", Type.Caption, color = C.Muted, tabular = true)
                    }
                }
            }
            if (log.ok && log.detail.isNotBlank()) {
                T(log.detail, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
            }
            T("点击收起", Type.Caption, color = C.Muted)
        }
    }
}
