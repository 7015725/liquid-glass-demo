package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.engine.ActionExecutionMode
import com.flowglass.engine.MatchMode
import com.flowglass.engine.QuitPolicy
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference

/**
 * Full-screen editor sub-page for a command's QuitSpec (shared by both auto and manual commands).
 * Quit triggers, conditions (with independent MatchMode), and post-quit actions stay completely
 * isolated from the main command lists.
 */
@Composable
internal fun CommandQuitEditorPage(
    state: AppState,
    cmd: Cmd,
    onAuthorization: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val quit = cmd.quit
    var pickingSection by remember { mutableStateOf<CommandSection?>(null) }

    BackHandler(enabled = true) {
        if (pickingSection != null) pickingSection = null else onBack()
    }

    fun updateQuit(transform: (QuitConfig) -> QuitConfig) {
        val latest = state.find(cmd.id)?.quit ?: cmd.quit
        state.setQuitConfig(cmd.id, transform(latest))
    }

    fun editQuitItem(section: CommandSection, item: CommandItem) {
        state.openComponentEditor(
            cmdId = cmd.id,
            section = section,
            item = item,
            customCommit = { saved ->
                updateQuit { q ->
                    when (section) {
                        CommandSection.TRIGGERS -> q.copy(triggers = q.triggers.map { if (it.id == saved.id) saved else it })
                        CommandSection.CONDITIONS -> q.copy(conditions = q.conditions.map { if (it.id == saved.id) saved else it })
                        CommandSection.ACTIONS -> q.copy(actions = q.actions.map { if (it.id == saved.id) saved else it })
                    }
                }
            },
        )
    }

    fun addQuitOption(section: CommandSection, option: CommandOption) {
        val meta = option.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
        val needsParams = meta != null && meta.params.isNotEmpty()
        if (needsParams) {
            state.startComponentDraft(
                cmdId = cmd.id,
                section = section,
                option = option,
                customCommit = { created ->
                    updateQuit { q ->
                        when (section) {
                            CommandSection.TRIGGERS -> q.copy(triggers = q.triggers + created)
                            CommandSection.CONDITIONS -> q.copy(conditions = q.conditions + created)
                            CommandSection.ACTIONS -> q.copy(actions = q.actions + created)
                        }
                    }
                },
            )
        } else {
            val created = CommandItem(
                id = newId(),
                name = option.name,
                parameter = option.defaultParameter,
                ic = option.ic,
                typeId = option.typeId,
            )
            updateQuit { q ->
                when (section) {
                    CommandSection.TRIGGERS -> q.copy(triggers = q.triggers + created)
                    CommandSection.CONDITIONS -> q.copy(conditions = q.conditions + created)
                    CommandSection.ACTIONS -> q.copy(actions = q.actions + created)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(C.Bg).testTag("command-quit-editor")) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            DetailTopBar(
                onBack = onBack,
                title = { T("退出指令", Type.Title, FontWeight.Bold) },
                subtitle = cmd.title.ifBlank { null },
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Enable switch + policy card
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedRectangle(Corners.Card))
                        .background(C.Card)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T("启用退出指令", Type.Body, FontWeight.SemiBold)
                            T(
                                "当下列退出触发器命中且退出条件满足时，先中止主任务未完成的动作，再执行退出后动作。",
                                Type.Caption,
                                color = C.Muted,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        if (AppStyle.current == UiStyle.MIUIX) {
                            Switch(
                                checked = quit.enabled,
                                onCheckedChange = { on -> updateQuit { it.copy(enabled = on) } },
                            )
                        } else {
                            val backdrop = LocalGlassBackdrop.current ?: com.kyant.backdrop.backdrops.rememberLayerBackdrop()
                            LiquidToggle(
                                selected = { quit.enabled },
                                onSelect = { on -> updateQuit { it.copy(enabled = on) } },
                                backdrop = backdrop,
                            )
                        }
                    }

                    Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))

                    val policies = listOf(
                        QuitPolicy.ONLY_WHEN_RUNNING,
                        QuitPolicy.ALWAYS,
                        QuitPolicy.ONCE,
                    )
                    val policyLabels = listOf("仅运行时", "总是执行", "每次仅一次")
                    val policySummaries = listOf(
                        "仅在主指令正在运行时响应退出",
                        "只要退出触发器与条件满足就执行",
                        "每次主指令启动后最多触发一次退出",
                    )
                    val selectedPolicy = policies.indexOf(quit.policy).coerceAtLeast(0)

                    if (AppStyle.current == UiStyle.MIUIX) {
                        val items = remember {
                            policyLabels.zip(policySummaries).map { (t, s) -> DropdownItem(text = t, summary = s) }
                        }
                        WindowSpinnerPreference(
                            items = items,
                            selectedIndex = selectedPolicy,
                            title = "执行策略",
                            summary = policySummaries[selectedPolicy],
                            insideMargin = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                            onSelectedIndexChange = { idx -> updateQuit { it.copy(policy = policies[idx]) } },
                        )
                    } else {
                        T("执行策略", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
                        val backdrop = LocalGlassBackdrop.current
                        if (backdrop != null) {
                            GlassSegmented(policyLabels, selectedPolicy, backdrop) { idx ->
                                updateQuit { it.copy(policy = policies[idx]) }
                            }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                policyLabels.forEachIndexed { idx, label ->
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .clip(RoundedRectangle(Corners.Md))
                                            .background(if (idx == selectedPolicy) C.PrimarySoft else C.Tonal)
                                            .editorAction("选择退出策略$label") { updateQuit { it.copy(policy = policies[idx]) } }
                                            .padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        T(label, Type.Caption, FontWeight.SemiBold, if (idx == selectedPolicy) C.Primary else C.OnSurfaceVar)
                                    }
                                }
                            }
                        }
                        T(policySummaries[selectedPolicy], Type.Caption, color = C.Muted)
                    }
                }

                // Quit triggers section
                QuitListCard(
                    title = "退出触发器",
                    emptyHint = "尚未添加退出触发器",
                    items = quit.triggers,
                    section = CommandSection.TRIGGERS,
                    onAdd = { pickingSection = CommandSection.TRIGGERS },
                    onEdit = { item -> editQuitItem(CommandSection.TRIGGERS, item) },
                    onToggle = { itemId ->
                        updateQuit { q ->
                            q.copy(triggers = q.triggers.map { if (it.id == itemId) it.copy(enabled = !it.enabled) else it })
                        }
                    },
                    onRemove = { itemId ->
                        updateQuit { q -> q.copy(triggers = q.triggers.filterNot { it.id == itemId }) }
                    },
                )

                // Quit conditions section + independent match mode
                QuitListCard(
                    title = "退出条件",
                    emptyHint = "留空表示退出触发器命中后直接退出",
                    items = quit.conditions,
                    section = CommandSection.CONDITIONS,
                    onAdd = { pickingSection = CommandSection.CONDITIONS },
                    onEdit = { item -> editQuitItem(CommandSection.CONDITIONS, item) },
                    onToggle = { itemId ->
                        updateQuit { q ->
                            q.copy(conditions = q.conditions.map { if (it.id == itemId) it.copy(enabled = !it.enabled) else it })
                        }
                    },
                    onRemove = { itemId ->
                        updateQuit { q -> q.copy(conditions = q.conditions.filterNot { it.id == itemId }) }
                    },
                    footer = if (quit.conditions.isNotEmpty()) {
                        {
                            val modes = listOf(MatchMode.ALL, MatchMode.ANY, MatchMode.NONE)
                            val labels = listOf("全部满足", "任一满足", "都不满足")
                            val sel = modes.indexOf(quit.conditionMatch.mode).coerceAtLeast(0)
                            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                            if (AppStyle.current == UiStyle.MIUIX) {
                                val items = remember {
                                    listOf(
                                        DropdownItem(text = "全部满足", summary = "多个退出条件全部满足才退出"),
                                        DropdownItem(text = "任一满足", summary = "任一退出条件满足即退出"),
                                        DropdownItem(text = "都不满足", summary = "所有退出条件都不满足才退出"),
                                    )
                                }
                                WindowSpinnerPreference(
                                    items = items,
                                    selectedIndex = sel,
                                    title = "退出条件匹配",
                                    summary = items[sel].summary,
                                    insideMargin = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                                    onSelectedIndexChange = { idx ->
                                        updateQuit { it.copy(conditionMatch = it.conditionMatch.copy(mode = modes[idx])) }
                                    },
                                )
                            } else {
                                T("退出条件匹配", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    labels.forEachIndexed { idx, label ->
                                        Box(
                                            Modifier
                                                .weight(1f)
                                                .clip(RoundedRectangle(Corners.Md))
                                                .background(if (idx == sel) C.PrimarySoft else C.Tonal)
                                                .editorAction("退出条件匹配$label") {
                                                    updateQuit { it.copy(conditionMatch = it.conditionMatch.copy(mode = modes[idx])) }
                                                }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            T(label, Type.Caption, FontWeight.SemiBold, if (idx == sel) C.Primary else C.OnSurfaceVar)
                                        }
                                    }
                                }
                            }
                        }
                    } else null,
                )

                // Post-quit actions + serial/parallel mode
                QuitListCard(
                    title = "退出后额外动作",
                    emptyHint = "可选；中止主任务后额外执行的清理动作",
                    items = quit.actions,
                    section = CommandSection.ACTIONS,
                    onAdd = { pickingSection = CommandSection.ACTIONS },
                    onEdit = { item -> editQuitItem(CommandSection.ACTIONS, item) },
                    onToggle = { itemId ->
                        updateQuit { q ->
                            q.copy(actions = q.actions.map { if (it.id == itemId) it.copy(enabled = !it.enabled) else it })
                        }
                    },
                    onRemove = { itemId ->
                        updateQuit { q -> q.copy(actions = q.actions.filterNot { it.id == itemId }) }
                    },
                    footer = if (quit.actions.size > 1) {
                        {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                            val isParallel = quit.actionMode == ActionExecutionMode.PARALLEL
                            if (AppStyle.current == UiStyle.MIUIX) {
                                val items = remember {
                                    listOf(
                                        DropdownItem(text = "串行执行", summary = "按顺序逐条执行退出后动作"),
                                        DropdownItem(text = "并行执行", summary = "同时并发执行所有退出后动作"),
                                    )
                                }
                                WindowSpinnerPreference(
                                    items = items,
                                    selectedIndex = if (isParallel) 1 else 0,
                                    title = "退出动作执行方式",
                                    summary = if (isParallel) "同时并发执行所有退出后动作" else "按顺序逐条执行退出后动作",
                                    insideMargin = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                                    onSelectedIndexChange = { idx ->
                                        updateQuit {
                                            it.copy(
                                                actionMode = if (idx == 1) ActionExecutionMode.PARALLEL else ActionExecutionMode.SERIAL,
                                            )
                                        }
                                    },
                                )
                            } else {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    T("退出动作并行执行", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar, modifier = Modifier.weight(1f))
                                    val backdrop = LocalGlassBackdrop.current ?: com.kyant.backdrop.backdrops.rememberLayerBackdrop()
                                    LiquidToggle(
                                        selected = { isParallel },
                                        onSelect = { on ->
                                            updateQuit {
                                                it.copy(
                                                    actionMode = if (on) ActionExecutionMode.PARALLEL else ActionExecutionMode.SERIAL,
                                                )
                                            }
                                        },
                                        backdrop = backdrop,
                                    )
                                }
                            }
                        }
                    } else null,
                )

                Spacer(Modifier.height(24.dp))
            }
        }

        val activePick = pickingSection
        if (activePick != null) {
            ComponentPickerPage(
                title = "添加退出${activePick.label}",
                section = activePick,
                onBack = { pickingSection = null },
                onLocked = { required ->
                    pickingSection = null
                    val page = when {
                        com.flowglass.engine.ExecutionLayer.XPOSED in required -> SettingsPage.LSPosed
                        com.flowglass.engine.ExecutionLayer.ROOT in required -> SettingsPage.Root
                        else -> SettingsPage.Layers
                    }
                    onAuthorization(page)
                },
                onPick = { option ->
                    pickingSection = null
                    addQuitOption(activePick, option)
                },
            )
        }
    }
}

@Composable
private fun QuitListCard(
    title: String,
    emptyHint: String,
    items: List<CommandItem>,
    section: CommandSection,
    onAdd: () -> Unit,
    onEdit: (CommandItem) -> Unit,
    onToggle: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedRectangle(Corners.Card))
            .background(C.Card)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            T(title, Type.Title, FontWeight.Bold, modifier = Modifier.weight(1f))
            if (items.isNotEmpty()) {
                T("${items.size}", Type.Label, color = C.Muted)
                Spacer(Modifier.width(8.dp))
            }
            EditorAddButton("添加", "添加$title", action = onAdd)
        }
        if (items.isEmpty()) {
            T(emptyHint, Type.BodySm, color = C.Muted)
        } else {
            items.forEachIndexed { idx, item ->
                if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                val summary = if (section == CommandSection.CONDITIONS) {
                    ActionSummary.conditionRowText(item)
                } else {
                    ActionSummary.parameterText(item).ifBlank { if (item.enabled) "点击配置参数" else "已停用" }
                }
                if (AppStyle.current == UiStyle.MIUIX) {
                    BasicComponent(
                        modifier = Modifier.fillMaxWidth(),
                        title = if (item.enabled) item.name else "${item.name}（已停用）",
                        summary = summary,
                        insideMargin = PaddingValues(horizontal = 2.dp, vertical = 8.dp),
                        onClick = { onEdit(item) },
                        endActions = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(
                                    Modifier
                                        .clip(RoundedRectangle(Corners.Md))
                                        .editorAction(if (item.enabled) "停用${item.name}" else "启用${item.name}") {
                                            onToggle(item.id)
                                        }
                                        .padding(6.dp),
                                ) {
                                    T(
                                        if (item.enabled) "启用" else "停用",
                                        Type.Caption,
                                        FontWeight.SemiBold,
                                        color = if (item.enabled) C.Primary else C.Muted,
                                    )
                                }
                                Box(
                                    Modifier
                                        .clip(RoundedRectangle(Corners.Md))
                                        .editorAction("删除${item.name}") { onRemove(item.id) }
                                        .padding(6.dp),
                                ) {
                                    LineIcon(Ic.Trash, C.Bad, 20.dp)
                                }
                            }
                        },
                    )
                } else {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .editorAction("编辑${item.name}参数") { onEdit(item) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T(
                                if (item.enabled) item.name else "${item.name}（已停用）",
                                Type.BodySm,
                                FontWeight.SemiBold,
                                color = if (item.enabled) C.OnSurface else C.Muted,
                            )
                            T(summary, Type.Caption, color = C.Muted, maxLines = 2)
                        }
                        Box(
                            Modifier
                                .clip(RoundedRectangle(Corners.Md))
                                .editorAction(if (item.enabled) "停用${item.name}" else "启用${item.name}") {
                                    onToggle(item.id)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            T(
                                if (item.enabled) "启用" else "停用",
                                Type.Caption,
                                FontWeight.SemiBold,
                                color = if (item.enabled) C.Primary else C.Muted,
                            )
                        }
                        Box(
                            Modifier
                                .clip(RoundedRectangle(Corners.Md))
                                .editorAction("删除${item.name}") { onRemove(item.id) }
                                .padding(6.dp),
                        ) {
                            LineIcon(Ic.Trash, C.Bad, 20.dp)
                        }
                    }
                }
            }
        }
        footer?.invoke()
    }
}
