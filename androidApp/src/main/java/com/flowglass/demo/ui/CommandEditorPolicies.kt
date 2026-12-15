package com.flowglass.demo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.demo.system.trigger.toSystemRuleEntry
import com.flowglass.engine.ActionExecutionMode
import com.flowglass.engine.MatchMode
import com.flowglass.engine.RuleConcurrency
import com.flowglass.engine.RunMode
import com.flowglass.engine.trigger.MAX_PARALLEL_RUNS
import com.flowglass.engine.trigger.MAX_QUEUED_RUNS
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference

/**
 * 折叠式进阶选项卡片：默认收起并在副标题汇总当前策略，展开后展示执行位置、触发器匹配与重复触发策略。
 * Miuix 模式下使用原生 `BasicComponent` + `WindowSpinnerPreference` / `WindowDropdownPreference`
 * 列表行布局；液态玻璃模式保持卡片与分段控件。
 */
@Composable
internal fun AdvancedOptionsCard(
    state: AppState,
    cmd: Cmd,
    staggerIndex: Int,
    onOpenQuit: (() -> Unit)? = null,
    onOpenHooks: (() -> Unit)? = null,
) {
    var expanded by remember(cmd.id) { mutableStateOf(false) }
    val chevronAngle by animateFloatAsState(if (expanded) 0f else 180f, effect(), label = "advancedChevron")
    val sideLabel = when (cmd.executionSide) {
        "app" -> "应用"
        "system" -> "系统"
        else -> "自动"
    }
    val matchLabel = if (cmd.triggerMatch.mode == MatchMode.ALL) "全部满足" else "任一满足"
    val runModeLabel = when (cmd.runMode) {
        RunMode.DROP -> "丢弃"
        RunMode.QUEUE -> "排队"
        RunMode.RESTART -> "重启"
        RunMode.PARALLEL -> "并行"
    }
    val actionModeLabel = if (cmd.actionMode == ActionExecutionMode.PARALLEL) "并行" else "串行"
    val concurrencyLabel = if (cmd.ruleConcurrency == RuleConcurrency.SYNC) "串行" else "并行"
    val collapsedSummary = if (cmd.auto) {
        "执行：$sideLabel · 触发：$matchLabel · 冲突：$runModeLabel"
    } else {
        "冲突：$runModeLabel · 动作：$actionModeLabel · 多指令：$concurrencyLabel"
    }
    val toggleLabel = if (expanded) "收起进阶选项" else "展开进阶选项"

    Column(
        Modifier.fillMaxWidth().testTag("section-advanced")
            .staggerIn(staggerIndex)
            .clip(RoundedRectangle(Corners.Card))
            .background(C.Card),
    ) {
        if (AppStyle.current == UiStyle.MIUIX) {
            BasicComponent(
                modifier = Modifier.fillMaxWidth().testTag("advanced-toggle")
                    .semantics { contentDescription = toggleLabel },
                title = "进阶选项",
                summary = if (expanded) null else collapsedSummary,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                endActions = {
                    LineIcon(Ic.ChevronUp, C.OnSurfaceVar, 20.dp, modifier = Modifier.rotate(chevronAngle))
                },
                onClick = { expanded = !expanded },
            )
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(spatial()) + fadeIn(effect()),
                exit = shrinkVertically(spatial()) + fadeOut(effect()),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    if (cmd.auto) {
                        AdvancedRowDivider()
                        ExecutionSideControls(state, cmd)
                    }
                    AdvancedRowDivider()
                    TriggerPolicyControls(state, cmd)
                    AdvancedRowDivider()
                    ExecutionConcurrencyControls(state, cmd)
                    if (onOpenQuit != null) {
                        AdvancedRowDivider()
                        AdvancedSubpageRow(
                            title = "退出指令",
                            summary = quitSummaryText(cmd),
                            testTag = "advanced-open-quit",
                            onClick = onOpenQuit,
                        )
                    }
                    if (onOpenHooks != null) {
                        AdvancedRowDivider()
                        AdvancedSubpageRow(
                            title = "生命周期钩子",
                            summary = hooksSummaryText(cmd),
                            testTag = "advanced-open-hooks",
                            onClick = onOpenHooks,
                        )
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().testTag("advanced-toggle")
                    .editorAction(toggleLabel) { expanded = !expanded }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("进阶选项", Type.Title, FontWeight.Bold)
                    if (!expanded) {
                        T(collapsedSummary, Type.Caption, color = C.Muted, maxLines = 1)
                    }
                }
                LineIcon(Ic.ChevronUp, C.OnSurfaceVar, 20.dp, modifier = Modifier.rotate(chevronAngle))
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(spatial()) + fadeIn(effect()),
                exit = shrinkVertically(spatial()) + fadeOut(effect()),
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                    if (cmd.auto) {
                        ExecutionSideControls(state, cmd)
                    }
                    TriggerPolicyControls(state, cmd)
                    ExecutionConcurrencyControls(state, cmd)
                    if (onOpenQuit != null) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                        AdvancedSubpageRow(
                            title = "退出指令",
                            summary = quitSummaryText(cmd),
                            testTag = "advanced-open-quit",
                            onClick = onOpenQuit,
                        )
                    }
                    if (onOpenHooks != null) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                        AdvancedSubpageRow(
                            title = "生命周期钩子",
                            summary = hooksSummaryText(cmd),
                            testTag = "advanced-open-hooks",
                            onClick = onOpenHooks,
                        )
                    }
                }
            }
        }
    }
}

private fun quitSummaryText(cmd: Cmd): String {
    val q = cmd.quit
    if (!q.enabled) return "未开启"
    val policy = when (q.policy) {
        com.flowglass.engine.QuitPolicy.ONLY_WHEN_RUNNING -> "仅运行时"
        com.flowglass.engine.QuitPolicy.ALWAYS -> "总是执行"
        com.flowglass.engine.QuitPolicy.ONCE -> "每次仅一次"
    }
    return "已开启 · $policy · ${q.triggers.size} 触发 / ${q.actions.size} 动作"
}

private fun hooksSummaryText(cmd: Cmd): String {
    val count = cmd.hooks.configuredGroupCount(cmd.auto)
    val total = if (cmd.auto) 5 else 2
    return if (count == 0) "未配置（共 $total 组时机）" else "已配置 $count/$total 组"
}

@Composable
private fun AdvancedSubpageRow(
    title: String,
    summary: String,
    testTag: String,
    onClick: () -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        BasicComponent(
            modifier = Modifier.fillMaxWidth().testTag(testTag),
            title = title,
            summary = summary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            endActions = { LineIcon(Ic.ChevronRight, C.Muted, 20.dp) },
            onClick = onClick,
        )
    } else {
        Row(
            Modifier.fillMaxWidth().testTag(testTag).editorAction("编辑$title", onClick).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T(title, Type.BodySm, FontWeight.SemiBold)
                T(summary, Type.Caption, color = C.Muted, maxLines = 1)
            }
            LineIcon(Ic.ChevronRight, C.Muted, 20.dp)
        }
    }
}

@Composable
private fun ExecutionConcurrencyControls(state: AppState, cmd: Cmd) {
    val actionSummary = if (cmd.actionMode == ActionExecutionMode.PARALLEL) {
        "同一列表中的多个动作同时并发执行"
    } else {
        "按顺序逐条执行任务动作（默认）"
    }
    val concurrencySummary = if (cmd.ruleConcurrency == RuleConcurrency.SYNC) {
        "与其他串行指令排队互斥执行"
    } else {
        "不同指令之间互不阻塞，可同时运行（默认）"
    }
    if (AppStyle.current == UiStyle.MIUIX) {
        val actionItems = remember {
            listOf(
                DropdownItem(text = "串行执行", summary = "按顺序逐条执行任务动作"),
                DropdownItem(text = "并行执行", summary = "同一列表中的多个动作同时并发执行"),
            )
        }
        val concurrencyItems = remember {
            listOf(
                DropdownItem(text = "异步并行", summary = "不同指令之间互不阻塞"),
                DropdownItem(text = "全局串行", summary = "与其他串行指令排队互斥执行"),
            )
        }
        WindowSpinnerPreference(
            items = actionItems,
            selectedIndex = if (cmd.actionMode == ActionExecutionMode.PARALLEL) 1 else 0,
            title = "任务内动作执行",
            summary = actionSummary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            onSelectedIndexChange = { index ->
                state.setActionMode(
                    cmd.id,
                    if (index == 1) ActionExecutionMode.PARALLEL else ActionExecutionMode.SERIAL,
                )
            },
        )
        AdvancedRowDivider()
        WindowSpinnerPreference(
            items = concurrencyItems,
            selectedIndex = if (cmd.ruleConcurrency == RuleConcurrency.SYNC) 1 else 0,
            title = "多指令同异步",
            summary = concurrencySummary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            onSelectedIndexChange = { index ->
                state.setRuleConcurrency(
                    cmd.id,
                    if (index == 1) RuleConcurrency.SYNC else RuleConcurrency.ASYNC,
                )
            },
        )
        return
    }
    T("任务内动作执行", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
    PolicySegmented(
        listOf("串行执行", "并行执行"),
        if (cmd.actionMode == ActionExecutionMode.PARALLEL) 1 else 0,
    ) { index ->
        state.setActionMode(
            cmd.id,
            if (index == 1) ActionExecutionMode.PARALLEL else ActionExecutionMode.SERIAL,
        )
    }
    T(actionSummary, Type.Caption, color = C.Muted)
    T("多指令同异步", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
    PolicySegmented(
        listOf("异步并行", "全局串行"),
        if (cmd.ruleConcurrency == RuleConcurrency.SYNC) 1 else 0,
    ) { index ->
        state.setRuleConcurrency(
            cmd.id,
            if (index == 1) RuleConcurrency.SYNC else RuleConcurrency.ASYNC,
        )
    }
    T(concurrencySummary, Type.Caption, color = C.Muted)
}

@Composable
private fun AdvancedRowDivider() {
    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(C.Divider))
}

/**
 * 执行位置：按键规则默认在系统侧跑，其他规则留在应用侧。选「系统」但动作不在白名单时先弹二次确认，
 * 选完仍然保留红字——发布时整条规则会回退到应用侧，用户需要知道。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExecutionSideControls(state: AppState, cmd: Cmd) {
    val blocked = remember(cmd.actions, cmd.triggers) {
        runCatching {
            cmd.toSystemRuleEntry().actions
                .filterNot { SystemActionWhitelist.supports(it.typeId) }
                .map { it.name.ifBlank { it.typeId } }
                .distinct()
        }.getOrDefault(emptyList())
    }
    val autoSide = remember(cmd.triggers, cmd.actions) {
        runCatching {
            val entry = cmd.toSystemRuleEntry()
            if (SystemActionWhitelist.canRunOnSystem(entry)) "system" else "app"
        }.getOrDefault("app")
    }
    var confirmSystem by remember(cmd.id) { mutableStateOf(false) }
    val sides = listOf("auto", "app", "system")
    val selected = sides.indexOf(cmd.executionSide).coerceAtLeast(0)
    val isWarning = cmd.executionSide == "system" && blocked.isNotEmpty()
    val summaryText = when {
        !state.running -> "引擎已暂停，恢复监听后生效"
        cmd.executionSide == "system" && blocked.isEmpty() ->
            "划掉流光后仍会在系统进程执行"
        cmd.executionSide == "app" -> "仅在流光进程内执行，划掉后不会触发"
        isWarning ->
            "含应用侧动作，实际回退到应用侧：${blocked.joinToString("、")}"
        autoSide == "system" -> "按键触发器与系统动作，当前在系统侧执行"
        blocked.isNotEmpty() ->
            "含应用侧动作（${blocked.joinToString("、")}），当前在应用侧执行"
        else -> "非按键触发器，当前在应用侧执行"
    }
    val onSelectSide: (Int) -> Unit = { index ->
        when (sides[index]) {
            "system" -> if (blocked.isEmpty()) state.setExecutionSide(cmd.id, "system") else confirmSystem = true
            else -> state.setExecutionSide(cmd.id, sides[index])
        }
    }

    if (AppStyle.current == UiStyle.MIUIX) {
        val items = remember {
            listOf(
                DropdownItem(text = "自动", summary = "按触发器与动作自动选择"),
                DropdownItem(text = "应用", summary = "仅在流光进程内执行"),
                DropdownItem(text = "系统", summary = "划掉流光后仍可在系统进程执行"),
            )
        }
        WindowSpinnerPreference(
            items = items,
            selectedIndex = selected,
            title = "执行位置",
            summary = summaryText,
            summaryColor = if (isWarning) BasicComponentDefaults.summaryColor(color = C.Bad) else BasicComponentDefaults.summaryColor(),
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            onSelectedIndexChange = onSelectSide,
        )
    } else {
        T("执行位置", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
        PolicySegmented(
            options = listOf("自动", "应用", "系统"),
            selected = selected,
            onSelect = onSelectSide,
        )
        T(
            summaryText,
            Type.Caption,
            color = if (isWarning) C.Bad else C.Muted,
        )
    }
    if (confirmSystem) {
        SystemSideWarningDialog(
            blocked = blocked,
            onCancel = { confirmSystem = false },
            onConfirm = {
                confirmSystem = false
                state.setExecutionSide(cmd.id, "system")
            },
        )
    }
}

@Composable
private fun SystemSideWarningDialog(
    blocked: List<String>,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(C.ScrimSubtle)
                .pointerInput(Unit) { detectTapGestures { onCancel() } },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp).fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Card)).background(C.Card).padding(20.dp)
                    .pointerInput(Unit) { detectTapGestures { } },
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("在系统进程执行？", Type.Section, FontWeight.Bold)
                T(
                    "这条规则包含只能在应用侧执行的动作：${blocked.joinToString("、")}。",
                    Type.BodySm, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm,
                )
                T(
                    "这些动作无法在系统进程运行，规则会整条回退到应用侧；应用被划掉时按键不会触发。",
                    Type.Caption, color = C.Bad, lineHeight = LineHeight.Label,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(Capsule()).background(C.Tonal)
                            .editorAction("取消切换执行位置") { onCancel() }.padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) { T("取消", Type.BodySm, FontWeight.SemiBold, maxLines = 1) }
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(Capsule()).background(C.Bad)
                            .editorAction("确认切换执行位置") { onConfirm() }.padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) { T("仍然选择系统", Type.BodySm, FontWeight.SemiBold, C.OnBad, maxLines = 1) }
                }
            }
        }
    }
}

@Composable
internal fun ConditionPolicyControls(state: AppState, cmd: Cmd) {
    val modes = listOf(MatchMode.ALL, MatchMode.ANY, MatchMode.NONE)
    val selected = modes.indexOf(cmd.conditionMatch.mode).coerceAtLeast(0)
    val hint = when (cmd.conditionMatch.mode) {
        MatchMode.ANY -> "任一条件满足就会执行"
        MatchMode.NONE -> "所有条件都不满足才会执行"
        MatchMode.ALL -> "多个条件全部满足才会执行"
        MatchMode.CUSTOM -> "当前使用未支持的自定义组合，请重新选择"
    }
    if (AppStyle.current == UiStyle.MIUIX) {
        val items = remember {
            listOf(
                DropdownItem(text = "全部满足", summary = "多个条件全部满足才会执行"),
                DropdownItem(text = "任一满足", summary = "任一条件满足就会执行"),
                DropdownItem(text = "都不满足", summary = "所有条件都不满足才会执行"),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        WindowSpinnerPreference(
            items = items,
            selectedIndex = selected,
            title = "条件匹配",
            summary = hint,
            insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
            onSelectedIndexChange = { index -> state.setConditionMatch(cmd.id, modes[index]) },
        )
        return
    }
    T("条件匹配", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
    PolicySegmented(listOf("全部满足", "任一满足", "都不满足"), selected) { index ->
        state.setConditionMatch(cmd.id, modes[index])
    }
    T(hint, Type.Caption, color = C.Muted)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggerPolicyControls(state: AppState, cmd: Cmd) {
    val all = cmd.triggerMatch.mode == MatchMode.ALL
    val windows = listOf(30, 60, 300)
    val windowIndex = windows.indexOf(cmd.triggerMatch.windowSeconds).coerceAtLeast(0)
    val matchSummary = if (all) {
        "状态按当前判断，事件需在窗口内发生"
    } else {
        "任一触发器命中即可执行"
    }
    val runModeSummary = when (cmd.runMode) {
        RunMode.DROP -> "正在执行时忽略新的触发"
        RunMode.QUEUE -> "最多排队 $MAX_QUEUED_RUNS 次，结束后依次执行"
        RunMode.RESTART -> "停止当前运行并重新开始"
        RunMode.PARALLEL -> "最多同时运行 $MAX_PARALLEL_RUNS 个实例，超出后丢弃"
    }

    if (AppStyle.current == UiStyle.MIUIX) {
        val matchItems = remember {
            listOf(
                DropdownItem(text = "任一满足", summary = "任一触发器命中即可执行"),
                DropdownItem(text = "全部满足", summary = "所有触发器均满足时才执行"),
            )
        }
        val windowLabels = remember { listOf("30 秒", "60 秒", "5 分钟") }
        val runModeItems = remember {
            listOf(
                DropdownItem(text = "丢弃", summary = "正在执行时忽略新的触发"),
                DropdownItem(text = "排队", summary = "结束后依次执行，最多 $MAX_QUEUED_RUNS 次"),
                DropdownItem(text = "重启", summary = "停止当前运行并重新开始"),
                DropdownItem(text = "并行", summary = "最多同时运行 $MAX_PARALLEL_RUNS 个实例"),
            )
        }
        if (cmd.auto) {
            WindowSpinnerPreference(
                items = matchItems,
                selectedIndex = if (all) 1 else 0,
                title = "触发器匹配",
                summary = matchSummary,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                onSelectedIndexChange = { index ->
                    state.setTriggerMatch(
                        cmd.id,
                        if (index == 1) MatchMode.ALL else MatchMode.ANY,
                    )
                },
            )
            AnimatedVisibility(
                visible = all,
                enter = expandVertically(spatial()) + fadeIn(effect()),
                exit = shrinkVertically(spatial()) + fadeOut(effect()),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    AdvancedRowDivider()
                    WindowDropdownPreference(
                        items = windowLabels,
                        selectedIndex = windowIndex,
                        title = "有效时间窗口",
                        summary = "事件型触发器需在该窗口内都发生过",
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        onSelectedIndexChange = { index -> state.setTriggerWindow(cmd.id, windows[index]) },
                    )
                }
            }
            AdvancedRowDivider()
        }
        WindowSpinnerPreference(
            items = runModeItems,
            selectedIndex = cmd.runMode.ordinal,
            title = if (cmd.auto) "重复触发策略" else "重复执行策略",
            summary = runModeSummary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            onSelectedIndexChange = { index -> state.setRunMode(cmd.id, RunMode.entries[index]) },
        )
        return
    }

    if (cmd.auto) {
        T("触发器匹配", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
        PolicySegmented(listOf("任一满足", "全部满足"), if (all) 1 else 0) { index ->
            state.setTriggerMatch(
                cmd.id,
                if (index == 1) MatchMode.ALL else MatchMode.ANY,
            )
        }
        if (all) {
            T("事件触发器的有效窗口", Type.Caption, color = C.Muted)
            PolicySegmented(listOf("30 秒", "60 秒", "5 分钟"), windowIndex) {
                state.setTriggerWindow(cmd.id, windows[it])
            }
        }
    }
    T(if (cmd.auto) "重复触发策略" else "重复执行策略", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
    PolicySegmented(
        RunMode.entries.map { mode ->
            when (mode) {
                RunMode.DROP -> "丢弃"
                RunMode.QUEUE -> "排队"
                RunMode.RESTART -> "重启"
                RunMode.PARALLEL -> "并行"
            }
        },
        cmd.runMode.ordinal,
    ) { state.setRunMode(cmd.id, RunMode.entries[it]) }
    if (cmd.auto) {
        T(matchSummary, Type.Caption, color = C.Muted)
    }
    T(runModeSummary, Type.Caption, color = C.Muted)
}

/** Glass segmented control when a backdrop is available, plain chips otherwise (previews/tests). */
@Composable
private fun PolicySegmented(
    options: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val backdrop = LocalGlassBackdrop.current
    if (backdrop != null) {
        GlassSegmented(options, selected, backdrop, modifier, onSelect)
    } else {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEachIndexed { index, label ->
                PolicyChip(label, index == selected, Modifier.weight(1f)) { onSelect(index) }
            }
        }
    }
}

@Composable
private fun PolicyChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier.heightIn(min = 48.dp).clip(Capsule()).background(if (selected) C.PrimarySoft else C.Tonal)
            .semantics { this.selected = selected }
            .pressable { onClick() }.padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        T(label, Type.Caption, FontWeight.SemiBold, if (selected) C.Primary else C.OnSurfaceVar)
    }
}
