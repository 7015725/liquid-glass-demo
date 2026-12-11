package com.flowglass.demo.ui

import android.content.Context
import android.content.Intent

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.exec.ComponentAvailability
import com.flowglass.demo.system.trigger.toSystemRuleEntry
import com.flowglass.demo.system.exec.LayerStatus
import com.flowglass.demo.system.exec.componentAvailability
import com.flowglass.demo.system.trigger.listenState
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.trigger.SystemActionWhitelist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.state.ToggleableState
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference

/** Editor UI; native execution lifetime is owned by ExecutionRuntime. */
@Composable
fun CommandEditorHost(state: AppState, backdrop: com.kyant.backdrop.backdrops.LayerBackdrop = rememberLayerBackdrop(), onAuthorization: (Int) -> Unit = { page ->
    state.closeEditor()
    state.settingsPage = page
}) {
    val scope = rememberCoroutineScope()
    val cmd = state.editing?.let(state::find)
    var last by remember { mutableStateOf<Cmd?>(null) }
    if (cmd != null) last = cmd
    val shown = cmd ?: last
    AnimatedVisibility(cmd != null,
        enter = fadeIn(effect()) + scaleIn(spatial(), initialScale = 0.96f),
        exit = fadeOut(effect()) + scaleOut(spatial(), targetScale = 0.96f)) {
        if (shown != null) key(shown.id) { CommandEditor(state, shown, scope, onAuthorization, backdrop) }
    }
}

@Composable
private fun CommandEditor(state: AppState, cmd: Cmd, scope: CoroutineScope, onAuthorization: (Int) -> Unit, backdrop: com.kyant.backdrop.backdrops.LayerBackdrop) {
    RefreshEditorRoot(state, cmd)
    val context = LocalContext.current
    val tick = com.flowglass.demo.system.SysTick.tick
    val issues = state.validationItems(cmd)
    var panel by remember { mutableStateOf<EditorPanel?>(null) }
    var moreOpen by remember { mutableStateOf(false) }
    val moreAnchor = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var titleFocused by remember { mutableStateOf(false) }
    val exec = state.executing[cmd.id] ?: 0
    val currentBlock = state.blockPath.lastOrNull()?.let { cmd.actions.findActionNode(it) }
    LaunchedEffect(cmd.id, cmd.actions, state.blockPath) {
        val valid = state.validBlockPath(state.blockPath)
        if (valid != state.blockPath) state.blockPath = valid
    }
    LaunchedEffect(cmd.id, state.blockPath) { panel = null }
    fun back() {
        if (panel != null) panel = null
        else if (state.blockPath.isNotEmpty()) state.backBlock()
        else state.closeEditor()
    }
    BackHandler(enabled = state.editing == cmd.id) { back() }
    // 输出变量入口在动作/触发器列表行上（与删除按钮同排）。这里用覆盖层而不是替换整页：
    // 列表一直留在组合里，返回时滚动位置和展开状态都不会被重置。
    val outputTarget = state.outputItemId?.let { id ->
        when {
            cmd.triggers.any { it.id == id } ->
                cmd.triggers.first { it.id == id } to CommandSection.TRIGGERS
            cmd.actions.findItem(id) != null ->
                requireNotNull(cmd.actions.findItem(id)) to CommandSection.ACTIONS
            else -> null
        }
    }
    if (outputTarget != null) {
        BackHandler(enabled = true) { state.outputItemId = null }
    }
    val editorScroll = rememberScrollState()
    val density = LocalDensity.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val edgePx = with(density) { 72.dp.toPx() }
    // `verticalScroll` does not follow a consumed drag gesture; nudge the page when the finger
    // reaches the viewport edge so a long task list remains sortable.
    val editorAutoScroll: (Float) -> Unit = { pointerY ->
        val delta = when {
            pointerY < edgePx -> (pointerY - edgePx) * 0.45f
            pointerY > screenHeightPx - edgePx -> (pointerY - (screenHeightPx - edgePx)) * 0.45f
            else -> 0f
        }
        if (delta != 0f) scope.launch { editorScroll.scrollBy(delta.coerceIn(-28f, 28f)) }
    }
    Box(Modifier.fillMaxSize().background(C.Bg).testTag("command-editor")
        .pointerInput(Unit) { detectTapGestures { } }) {
    // Record the page content only; the glass panels below stay outside this wrapper so they
    // never sample themselves and the producer remains attached on nested block pages too.
    Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
    if (currentBlock == null) {
    Column(Modifier.fillMaxSize()
        .then(if (panel != null) Modifier.clearAndSetSemantics { } else Modifier)
        .statusBarsPadding().navigationBarsPadding().imePadding()
        .verticalScroll(editorScroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DetailTopBar(
            onBack = { back() },
            title = {
                // BasicTextField cannot ellipsize when unfocused; show a one-line preview and
                // swap in the editable field only while it has focus.
                val titleText = state.editorTitleDraft ?: cmd.title
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (!titleFocused) {
                        T(
                            cmd.title.ifEmpty { "指令名称" }, Type.Title, FontWeight.Bold,
                            if (cmd.title.isEmpty()) C.Muted else C.OnSurface,
                            modifier = Modifier.fillMaxWidth(), maxLines = 1,
                        )
                    } else if (titleText.isEmpty()) {
                        T(
                            "指令名称", Type.Title, FontWeight.Bold, C.Muted,
                            modifier = Modifier.fillMaxWidth(), maxLines = 1,
                        )
                    }
                    val field = Modifier.fillMaxWidth().testTag("editor-name").imeAutoScroll()
                        .onFocusChanged {
                            val wasFocused = titleFocused
                            titleFocused = it.isFocused
                            if (wasFocused && !it.isFocused) state.clearTitleDraft()
                        }
                        .alpha(if (titleFocused) 1f else 0f)
                    if (AppStyle.current == UiStyle.MIUIX) {
                        // Transparent, borderless and margin-free so the title stays bare text inside the header.
                        MiuixTextField(
                            titleText,
                            { state.setTitle(cmd.id, it) },
                            field,
                            singleLine = true,
                            placeholder = null,
                            textStyle = TextStyle(
                                color = C.OnSurface,
                                fontSize = Type.Title,
                                fontWeight = FontWeight.Bold,
                            ),
                            containerColor = androidx.compose.ui.graphics.Color.Transparent,
                            focusBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                            insideMargin = androidx.compose.ui.unit.DpSize(0.dp, 0.dp),
                        )
                    } else {
                        BasicTextField(
                            titleText, { state.setTitle(cmd.id, it) },
                            field,
                            textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Title, fontWeight = FontWeight.Bold),
                            singleLine = true,
                            cursorBrush = SolidColor(C.Primary),
                        )
                    }
                }
            },
            trailing = {
                EditorRunButton(
                    exec,
                    Modifier.testTag("editor-execute"),
                    height = TopBarControlVisual,
                    onClick = { state.execute(cmd, scope, if (cmd.auto) "手动测试" else "手动执行") },
                    onStop = if (exec == 1) ({ state.stopExecution(cmd.id) }) else null,
                )
                TopBarIconButton(
                    Ic.More, "更多",
                    modifier = Modifier.trackMenuAnchor(moreAnchor, moreOpen),
                ) { moreOpen = true }
            },
        )
        if (cmd.descriptionEdited && cmd.desc.isNotBlank()) {
            T(cmd.desc, Type.Label, color = C.OnSurfaceVar, maxLines = 2, lineHeight = 18.sp)
        }
        if (cmd.auto) {
            val listen = cmd.listenState(state.running, context)
            val statusCardBackdrop = rememberLayerBackdrop()
            Box(
                Modifier
                    .fillMaxWidth()
                    // Same radius as the section and advanced cards below; this is a card too.
                    .clip(RoundedRectangle(Corners.Card)),
            ) {
                Box(Modifier.matchParentSize().layerBackdrop(statusCardBackdrop).background(C.Card))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(
                                if (cmd.enabled) "自动监听已开启" else "自动监听已关闭",
                                Type.Body,
                                FontWeight.SemiBold,
                            )
                            if (cmd.enabled && listen != com.flowglass.demo.system.trigger.RuleListenState.STARTING) {
                                Spacer(Modifier.width(8.dp))
                                ListenStatePill(listen)
                            }
                        }
                        T(
                            when {
                                !cmd.enabled -> "开启后将在满足触发条件时自动执行"
                                !state.running -> "总引擎已暂停，恢复后立即生效"
                                else -> "满足下方触发器与条件时自动运行动作"
                            },
                            Type.Caption,
                            color = C.Muted,
                            lineHeight = 16.sp,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    LiquidToggle(
                        { cmd.enabled },
                        { desired ->
                            if (desired == cmd.enabled) return@LiquidToggle
                            if (desired) {
                                if (issues.isNotEmpty()) state.editorNotice = issues.first().text
                                else PermissionGate.request(state, cmd, context, true)
                            } else {
                                PermissionGate.request(state, cmd, context, false)
                            }
                        },
                        statusCardBackdrop,
                        Modifier.testTag("editor-toggle"),
                        label = "启用指令",
                    )
                }
            }
        }
        StorageErrorNotice(state.storageError)
        state.editorNotice?.let { notice ->
            NoticeCard(notice, C.Mid, C.MidSoft) { state.editorNotice = null }
        }
        ValidationBanner(state, cmd, issues)
        MissingPermissionNotice(cmd) { onAuthorization(SettingsPage.Permissions) }
        val sections = if (cmd.auto) CommandSection.entries else listOf(CommandSection.ACTIONS)
        sections.forEachIndexed { i, section ->
            Column(Modifier.fillMaxWidth().testTag("section-${section.name}")
                .staggerIn(i).background(C.Card, RoundedRectangle(Corners.Card)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T(section.label, Type.Title, FontWeight.Bold, modifier = Modifier.weight(1f))
                    T("${if (section == CommandSection.ACTIONS) cmd.actions.size else cmd.items(section).size}", Type.Label, color = C.Muted)
                    Spacer(Modifier.width(10.dp))
                    EditorPill("添加", "添加${section.label}") { panel = EditorPanel.Add(section) }
                }
                if (cmd.items(section).isEmpty()) T("尚未添加${section.label}", Type.BodySm, color = C.Muted)
                if (section == CommandSection.ACTIONS) {
                    ActionList(
                        state = state, cmd = cmd, items = cmd.actions, depth = 0,
                        parentId = null, branch = null, onPanel = { panel = it },
                        cards = true, flat = true, onOpenBlock = { state.openBlock(it) },
                        onDragPointer = editorAutoScroll,
                    )
                } else {
                    ConfigItemList(state, cmd, section, cmd.items(section), onDragPointer = editorAutoScroll)
                }
                if (section == CommandSection.CONDITIONS && cmd.items(section).isNotEmpty()) {
                    ConditionPolicyControls(state, cmd)
                }
            }
        }
        if (cmd.auto) {
            AdvancedOptionsCard(state, cmd, sections.size)
        }
        Spacer(Modifier.height(16.dp))
    }
    } else {
        BlockPage(state, cmd, currentBlock) { panel = it }
    }
    }
    if (confirmDelete) {
        DeleteCommandDialog(
            title = cmd.title,
            onCancel = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                state.delete(cmd.id)
            },
        )
    }
    val addPanel = panel as? EditorPanel.Add
    if (addPanel != null) {
        ComponentPickerPage(
            title = "添加${addPanel.section.label}",
            section = addPanel.section,
            onBack = { panel = null },
            onLocked = { required ->
                panel = null
                val page = when {
                    ExecutionLayer.XPOSED in required -> SettingsPage.LSPosed
                    ExecutionLayer.ROOT in required -> SettingsPage.Root
                    else -> SettingsPage.Layers
                }
                onAuthorization(page)
            },
            onPick = { option ->
                panel = null
                val meta = option.typeId?.let {
                    com.flowglass.engine.BuiltInComponents.registry().find(it)
                }
                if (meta != null &&
                    componentAvailability(meta, LayerStatus.current()) is ComponentAvailability.AvailableWithHint
                ) {
                    state.editorNotice =
                        "系统框架前台事件未就绪：请到设置 → LSPosed 激活页打开「系统框架前台事件」并重启手机。"
                }
                val block = meta?.block
                when {
                    // Blocks keep their parameters on the block page; add and jump there.
                    block == com.flowglass.engine.BlockKind.LOOP ||
                        block == com.flowglass.engine.BlockKind.WAIT ||
                        block == com.flowglass.engine.BlockKind.FOREACH ||
                        block == com.flowglass.engine.BlockKind.SWITCH -> {
                        val id = state.addComponentDirect(
                            cmd.id, addPanel.section, option, addPanel.parentId, addPanel.branch,
                        )
                        state.openBlock(id)
                    }
                    // Parameterless components (if, break, toastless actions, ...) are
                    // complete as soon as they are picked.
                    meta == null || meta.params.isEmpty() -> {
                        state.addComponentDirect(
                            cmd.id, addPanel.section, option, addPanel.parentId, addPanel.branch,
                        )
                    }
                    else -> state.startComponentDraft(
                        cmd.id, addPanel.section, option, addPanel.parentId, addPanel.branch,
                    )
                }
            },
        )
    } else {
        panel?.let { active ->
            EditorGlassPanel(backdrop, when (active) {
                is EditorPanel.Add -> "添加${active.section.label}"
                is EditorPanel.Move -> "移动到…"
                EditorPanel.Description -> "编辑描述"
                EditorPanel.Icons -> "选择图标"
                EditorPanel.Variables -> "变量"
            },
                bottom = active is EditorPanel.Move,
                contentScrollable = active != EditorPanel.Icons,
                maxHeightFraction = if (active == EditorPanel.Icons) 0.90f else 0.78f,
                onClose = { panel = null }) {
                when (active) {
                    EditorPanel.Icons -> CommandIconPicker(state, cmd, onPicked = { panel = null })
                    is EditorPanel.Add -> Unit
                    is EditorPanel.Move -> MoveToPanel(state, cmd, active.sourceId) { panel = null }
                    EditorPanel.Description -> DescriptionPanel(state, cmd) { panel = null }
                    EditorPanel.Variables -> VariablePanel(state, cmd)
                }
            }
        }
    }
    if (outputTarget != null) {
        // 覆盖层而不是替换整页：下层列表保持组合，返回时滚动位置不会回到顶部。
        val (outputItem, outputSection) = outputTarget
        key(cmd.id, outputItem.id) {
            Box(
                Modifier.fillMaxSize().zIndex(3f)
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                ComponentOutputPage(
                    item = outputItem,
                    section = outputSection,
                    cmdTitle = cmd.title,
                    onBack = { state.outputItemId = null },
                    onSave = { outputs ->
                        state.updateItemOutputs(cmd.id, outputSection, outputItem.id, outputs)
                        state.outputItemId = null
                    },
                    validateName = { name ->
                        VariableCatalog.validateName(
                            state, name, cmd.id, com.flowglass.engine.VariableScope.OUTPUT,
                            ignoreOwner = cmd.id,
                            ignoreItem = outputItem.id,
                        )
                    },
                )
            }
        }
    }
        // Drawn in the editor root, not a Popup, so it can sample the page behind it as glass.
        OverlayMenu(
            anchor = moreAnchor.value,
            open = moreOpen,
            onDismiss = { moreOpen = false },
            items = listOf(
                MenuItemSpec("编辑描述", Ic.Edit) { moreOpen = false; panel = EditorPanel.Description },
                MenuItemSpec("变量", Ic.Variable) { moreOpen = false; panel = EditorPanel.Variables },
                MenuItemSpec("换图标", Ic.Image) { moreOpen = false; panel = EditorPanel.Icons },
                MenuItemSpec("创建副本", Ic.Copy) {
                    moreOpen = false
                    state.duplicate(cmd.id)?.let { copyId ->
                        state.openEditor(copyId)
                        state.editorNotice = "已创建副本"
                    }
                },
                MenuItemSpec("分享", Ic.Share) { moreOpen = false; shareCommand(context, cmd) },
                MenuItemSpec("删除指令", Ic.Trash, danger = true) {
                    moreOpen = false
                    confirmDelete = true
                },
            ),
            backdrop = backdrop,
        )
    }
}

private fun AppState.validateOutputName(cmdId: Long, itemId: Long, name: String): String? =
    VariableCatalog.validateName(
        this, name, ownerId = cmdId, scope = com.flowglass.engine.VariableScope.OUTPUT, ignoreItem = itemId,
    )

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BlockPage(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
) {
    val meta = block.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
    val kind = meta?.block
    var outputPage by rememberSaveable(block.id) { mutableStateOf(false) }
    if (outputPage && meta != null) {
        val closeOutputs: () -> Unit = { outputPage = false }
        BackHandler(enabled = state.editing == cmd.id, onBack = closeOutputs)
        ComponentOutputPage(
            item = block,
            section = CommandSection.ACTIONS,
            cmdTitle = cmd.title,
            onBack = closeOutputs,
            onSave = { outputs ->
                state.updateBlockOutputs(cmd.id, block.id, outputs)
                closeOutputs()
            },
            validateName = { name -> state.validateOutputName(cmd.id, block.id, name) },
        )
        return
    }
    val crumbs = buildList {
        add(cmd.title)
        state.blockPath.forEach { id -> cmd.actions.findActionNode(id)?.let { add(it.name) } }
    }
    val blockScroll = rememberScrollState()
    val blockScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenHeightPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val edgePx = with(density) { 72.dp.toPx() }
    val blockAutoScroll: (Float) -> Unit = { pointerY ->
        val delta = when {
            pointerY < edgePx -> (pointerY - edgePx) * 0.45f
            pointerY > screenHeightPx - edgePx -> (pointerY - (screenHeightPx - edgePx)) * 0.45f
            else -> 0f
        }
        if (delta != 0f) blockScope.launch { blockScroll.scrollBy(delta.coerceIn(-28f, 28f)) }
    }
    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("block-page")
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(blockScroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DetailTopBar(
            onBack = { state.backBlock() },
            title = { T(block.name, Type.Title, FontWeight.Bold, modifier = Modifier.fillMaxWidth(), maxLines = 1) },
            trailing = {
                TopBarIconButton(Ic.UpDown, "移动到其他位置") { onPanel(EditorPanel.Move(block.id)) }
                if (meta != null) TopBarIconButton(Ic.OutputVars, "配置输出变量") { outputPage = true }
            },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            crumbs.forEachIndexed { index, label ->
                Box(
                    Modifier.clip(Capsule())
                        .background(if (index == crumbs.lastIndex) C.PrimarySoft else C.Card)
                        .pressable {
                            if (index == 0) state.gotoBlock(-1) else state.gotoBlock(index - 1)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    T(label, Type.Caption, FontWeight.SemiBold, if (index == crumbs.lastIndex) C.Primary else C.OnSurfaceVar, maxLines = 1)
                }
                if (index < crumbs.lastIndex) LineIcon(Ic.ChevronRight, C.Muted, 14.dp)
            }
        }
        ValidationBanner(
            state, cmd,
            state.validationItems(cmd).filter { issue ->
                issue.ownerId?.let { owner -> state.blockPathTo(owner)?.contains(block.id) == true } == true
            },
        )
        when (kind) {
            com.flowglass.engine.BlockKind.IF -> IfBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            com.flowglass.engine.BlockKind.LOOP -> LoopBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            com.flowglass.engine.BlockKind.WAIT -> WaitBlockSections(state, cmd, block, onPanel)
            com.flowglass.engine.BlockKind.FOREACH -> ForeachBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            com.flowglass.engine.BlockKind.SWITCH -> SwitchBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            else -> Unit
        }
        BlockEnabledSection(
            enabled = block.enabled,
            onEnabled = { checked -> state.setItemEnabled(cmd.id, block.id, checked) },
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PageSection(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag(tag).background(C.Card, RoundedRectangle(Corners.Card)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(title, Type.Section, FontWeight.Bold)
        content()
    }
}

@Composable
private fun ConditionSection(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
) {
    if (block.conditions.isEmpty()) T("还没有条件", Type.Label, color = C.Muted)
    block.conditions.forEach { condition ->
        ConditionLine(
            state = state, cmd = cmd, item = block, branch = null,
            condition = condition,
        )
    }
    EditorPill("＋ 添加条件", "添加条件") {
        onPanel(EditorPanel.Add(CommandSection.CONDITIONS, block.id))
    }
}

@Composable
private fun StepSection(
    state: AppState,
    cmd: Cmd,
    items: List<CommandItem>,
    parentId: Long,
    branch: Int?,
    addTag: String,
    addLabel: String,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    if (items.isEmpty()) T("还没有步骤", Type.Label, color = C.Muted)
    ActionList(
        state = state, cmd = cmd, items = items, depth = 0,
        parentId = parentId, branch = branch, onPanel = onPanel,
        cards = true, flat = true, onOpenBlock = { state.openBlock(it) },
        onDragPointer = onDragPointer,
    )
    BlockAddButton(
        label = addLabel,
        tag = addTag,
        entries = listOf(AddMenuEntry("步骤") { onPanel(EditorPanel.Add(CommandSection.ACTIONS, parentId, branch)) }),
    )
}

@Composable
private fun IfBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    PageSection("如果", "block-page-section-if") {
        ConditionSection(state, cmd, block, onPanel)
    }
    PageSection("就", "block-page-section-then") {
        StepSection(
            state = state, cmd = cmd, items = block.children, parentId = block.id, branch = null,
            addTag = "block-page-add-${block.id}",
            addLabel = "向就添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
        )
    }
    val elseIndex = block.branches.indexOfFirst { it.conditions.isEmpty() }
    PageSection("否则", "block-page-section-else") {
        if (elseIndex < 0) {
            EditorPill("＋ 添加否则", "添加否则", Modifier.testTag("block-page-add-else-${block.id}")) {
                state.addBranch(cmd.id, block.id, withCondition = false)
            }
        } else {
            val branch = block.branches[elseIndex]
            StepSection(
                state = state, cmd = cmd, items = branch.children,
                parentId = block.id, branch = elseIndex,
                addTag = "block-page-add-else-step-${block.id}",
                addLabel = "向否则添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
            )
        }
    }
}

@Composable
private fun LoopBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    val mode = block.parameter.substringBefore('|').trim().ifBlank { "按次数" }
    val timesLoop = mode in listOf("按次数", "times")
    var timesText by remember(block.id) { mutableStateOf(block.parameter.substringAfter('|', "3")) }
    LaunchedEffect(block.parameter) {
        val incoming = block.parameter.substringAfter('|', "3")
        if (incoming != timesText && incoming.toIntOrNull() != timesText.toIntOrNull()) timesText = incoming
    }
    fun setMode(nextMode: String) {
        val times = timesText.toIntOrNull()?.coerceIn(1, 1000) ?: 3
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "$nextMode|$times")
    }
    PageSection("方式", "block-page-section-mode") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip("按次数", timesLoop, "循环方式：按次数") { setMode("按次数") }
            ModeChip("条件循环", !timesLoop, "循环方式：条件循环") { setMode("条件成立时一直循环") }
        }
        if (timesLoop) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                T("次数", Type.BodySm, color = C.OnSurfaceVar)
                if (AppStyle.current == UiStyle.MIUIX) {
                    MiuixTextField(
                        timesText,
                        { raw ->
                            timesText = raw.filter(Char::isDigit).take(4)
                            val times = timesText.toIntOrNull()
                            if (times != null && times in 1..1000) {
                                state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "按次数|$times")
                            }
                        },
                        Modifier.width(84.dp).testTag("loop-times-field").imeAutoScroll(),
                        singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        ),
                        inputTransformation = digitsOnly(4),
                    )
                } else {
                    BasicTextField(
                        timesText,
                        { raw ->
                            timesText = raw.filter(Char::isDigit).take(4)
                            val times = timesText.toIntOrNull()
                            if (times != null && times in 1..1000) {
                                state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "按次数|$times")
                            }
                        },
                        Modifier.width(84.dp).testTag("loop-times-field").imeAutoScroll()
                            .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(horizontal = 10.dp, vertical = 8.dp),
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                        singleLine = true,
                        cursorBrush = SolidColor(C.Primary),
                    )
                }
                T("1–1000 次", Type.Caption, color = C.Muted)
            }
        } else {
            ConditionSection(state, cmd, block, onPanel)
        }
    }
    PageSection("循环体", "block-page-section-body") {
        StepSection(
            state = state, cmd = cmd, items = block.children, parentId = block.id, branch = null,
            addTag = "block-page-add-${block.id}",
            addLabel = "向循环体添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
        )
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, description: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(Capsule()).background(if (selected) C.PrimarySoft else C.Tonal)
            .editorAction(description, onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    ) { T(label, Type.Label, FontWeight.SemiBold, if (selected) C.Primary else C.OnSurfaceVar, maxLines = 1) }
}

@Composable
private fun BlockEnabledSection(
    enabled: Boolean,
    onEnabled: (Boolean) -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        top.yukonga.miuix.kmp.basic.Card(
            modifier = Modifier.fillMaxWidth().testTag("block-enabled-card"),
        ) {
            top.yukonga.miuix.kmp.preference.SwitchPreference(
                title = "启用此流程块",
                summary = "关闭后执行流程将临时跳过该块及其内部步骤",
                checked = enabled,
                onCheckedChange = onEnabled,
            )
        }
        return
    }
    val backdrop = rememberLayerBackdrop()
    Row(
        Modifier.fillMaxWidth().testTag("block-enabled-card")
            .clip(RoundedRectangle(Corners.Card)).background(C.Card)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T("启用此流程块", Type.Body, FontWeight.Medium)
            T("关闭后执行流程将临时跳过该块及其内部步骤", Type.Caption, color = C.Muted)
        }
        com.flowglass.demo.liquid.LiquidToggle(
            selected = { enabled },
            onSelect = onEnabled,
            backdrop = backdrop,
            label = "启用此流程块",
        )
    }
}

@Composable
private fun BlockTextInput(
    value: String,
    placeholder: String,
    tag: String,
    onValueChange: (String) -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        MiuixTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
            placeholder = placeholder,
            singleLine = true,
        )
    } else {
        Box(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty()) T(placeholder, Type.Body, color = C.Muted, maxLines = 1)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                singleLine = true,
                cursorBrush = SolidColor(C.Primary),
            )
        }
    }
}

@Composable
private fun ForeachBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    val meta = remember { com.flowglass.engine.BuiltInComponents.registry().find("block.foreach") }
    val parsed = remember(block.parameter) {
        meta?.let { runCatching { com.flowglass.engine.ParameterCodec.parseComponent(it, block.parameter) }.getOrNull() }
            .orEmpty()
    }
    var sourceText by remember(block.id) {
        mutableStateOf((parsed["source"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty())
    }
    val currentSeparator = (parsed["separator"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "auto"
    var customSepText by remember(block.id) {
        mutableStateOf((parsed["customSeparator"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ",")
    }
    fun commit(nextSource: String, nextSeparator: String, nextCustom: String) {
        val m = meta ?: return
        val formatted = com.flowglass.engine.ParameterCodec.formatComponent(
            m,
            mapOf(
                "source" to kotlinx.serialization.json.JsonPrimitive(nextSource),
                "separator" to kotlinx.serialization.json.JsonPrimitive(nextSeparator),
                "customSeparator" to kotlinx.serialization.json.JsonPrimitive(nextCustom),
            ),
        )
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, formatted)
    }
    PageSection("遍历设置", "block-page-section-foreach") {
        T("数据源（列表变量 {列表} 或分隔文本）", Type.Caption, color = C.OnSurfaceVar)
        BlockTextInput(sourceText, "例如：{items} 或 苹果,香蕉,橙子", "foreach-source-field") { next ->
            sourceText = next
            commit(next, currentSeparator, customSepText)
        }
        T("分隔符", Type.Caption, color = C.OnSurfaceVar)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "auto" to "自动",
                "newline" to "换行",
                "comma" to "逗号",
                "pipe" to "竖线",
                "space" to "空格",
                "custom" to "自定义",
            ).forEach { (key, label) ->
                ModeChip(label, currentSeparator == key, "分隔符：$label") {
                    commit(sourceText, key, customSepText)
                }
            }
        }
        if (currentSeparator == "custom") {
            T("自定义分隔符", Type.Caption, color = C.OnSurfaceVar)
            BlockTextInput(customSepText, "输入自定义分隔符", "foreach-custom-sep-field") { next ->
                customSepText = next
                commit(sourceText, currentSeparator, next)
            }
        }
    }
    PageSection("循环体", "block-page-section-body") {
        StepSection(
            state = state, cmd = cmd, items = block.children, parentId = block.id, branch = null,
            addTag = "block-page-add-${block.id}",
            addLabel = "向循环体添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
        )
    }
}

@Composable
private fun SwitchBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    val meta = remember { com.flowglass.engine.BuiltInComponents.registry().find("block.switch") }
    val parsed = remember(block.parameter) {
        meta?.let { runCatching { com.flowglass.engine.ParameterCodec.parseComponent(it, block.parameter) }.getOrNull() }
            .orEmpty()
    }
    var subjectText by remember(block.id) {
        mutableStateOf((parsed["subject"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty())
    }
    val currentMatchMode = (parsed["matchMode"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "exact"
    fun commit(nextSubject: String, nextMode: String) {
        val m = meta ?: return
        val formatted = com.flowglass.engine.ParameterCodec.formatComponent(
            m,
            mapOf(
                "subject" to kotlinx.serialization.json.JsonPrimitive(nextSubject),
                "matchMode" to kotlinx.serialization.json.JsonPrimitive(nextMode),
            ),
        )
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, formatted)
    }
    PageSection("分流设置", "block-page-section-switch") {
        T("待匹配值（支持变量，如 {status}）", Type.Caption, color = C.OnSurfaceVar)
        BlockTextInput(subjectText, "输入变量或文本", "switch-subject-field") { next ->
            subjectText = next
            commit(next, currentMatchMode)
        }
        T("匹配方式", Type.Caption, color = C.OnSurfaceVar)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "exact" to "精确匹配",
                "ignore_case" to "忽略大小写",
                "contains" to "包含",
                "regex" to "正则",
            ).forEach { (key, label) ->
                ModeChip(label, currentMatchMode == key, "匹配方式：$label") {
                    commit(subjectText, key)
                }
            }
        }
    }
    PageSection("分支", "block-page-section-cases") {
        if (block.branches.isEmpty()) T("还没有分支，请点击下方添加", Type.Label, color = C.Muted)
        block.branches.forEachIndexed { branchIndex, branch ->
            val isDefault = branch.caseValue.isBlank() && branch.conditions.isEmpty()
            Column(
                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        if (isDefault) "默认分支（兜底）" else "分支 ${branchIndex + 1}",
                        Type.BodySm,
                        FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    EditorIconButton(Ic.Close, "删除分支${branchIndex + 1}") {
                        state.removeBranch(cmd.id, block.id, branchIndex)
                    }
                }
                BlockTextInput(
                    value = branch.caseValue,
                    placeholder = "留空则作为默认分支（其他情况）",
                    tag = "switch-case-field-${block.id}-$branchIndex",
                ) { next ->
                    state.setBranchCaseValue(cmd.id, block.id, branchIndex, next)
                }
                StepSection(
                    state = state, cmd = cmd, items = branch.children,
                    parentId = block.id, branch = branchIndex,
                    addTag = "switch-branch-add-${block.id}-$branchIndex",
                    addLabel = "向该分支添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorPill("＋ 添加匹配分支", "添加匹配分支", Modifier.testTag("switch-add-case-${block.id}")) {
                state.addCaseBranch(cmd.id, block.id, "分支${block.branches.size + 1}")
            }
            if (block.branches.none { it.caseValue.isBlank() && it.conditions.isEmpty() }) {
                EditorPill("＋ 添加默认分支", "添加默认分支", Modifier.testTag("switch-add-default-${block.id}")) {
                    state.addCaseBranch(cmd.id, block.id, "")
                }
            }
        }
    }
}

@Composable
private fun WaitBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
) {
    var timeoutText by remember(block.id) { mutableStateOf(waitTimeoutSeconds(block.parameter).toString()) }
    LaunchedEffect(block.parameter) {
        val incoming = waitTimeoutSeconds(block.parameter).toString()
        if (incoming != timeoutText) timeoutText = incoming
    }
    PageSection("等待条件", "block-page-section-wait-condition") {
        ConditionSection(state, cmd, block, onPanel)
    }
    PageSection("超时", "block-page-section-timeout") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T("最长等待", Type.BodySm, color = C.OnSurfaceVar)
            if (AppStyle.current == UiStyle.MIUIX) {
                MiuixTextField(
                    timeoutText,
                    { raw ->
                        timeoutText = raw.filter(Char::isDigit).take(4)
                        val seconds = timeoutText.toIntOrNull()
                        if (seconds != null && seconds in 1..3600) {
                            val poll = block.parameter.substringAfter('|', "1 秒").ifBlank { "1 秒" }
                            state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "$seconds 秒|$poll")
                        }
                    },
                    Modifier.width(84.dp).testTag("wait-timeout-field").imeAutoScroll(),
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                    inputTransformation = digitsOnly(4),
                )
            } else {
                BasicTextField(
                    timeoutText,
                    { raw ->
                        timeoutText = raw.filter(Char::isDigit).take(4)
                        val seconds = timeoutText.toIntOrNull()
                        if (seconds != null && seconds in 1..3600) {
                            val poll = block.parameter.substringAfter('|', "1 秒").ifBlank { "1 秒" }
                            state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "$seconds 秒|$poll")
                        }
                    },
                    Modifier.width(84.dp).testTag("wait-timeout-field").imeAutoScroll()
                        .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(horizontal = 10.dp, vertical = 8.dp),
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                    singleLine = true,
                    cursorBrush = SolidColor(C.Primary),
                )
            }
            T("秒（1–3600）", Type.Caption, color = C.Muted)
        }
    }
}

private fun waitTimeoutSeconds(parameter: String): Int {
    val head = parameter.substringBefore('|').trim()
    val match = Regex("""([0-9]+)\s*(毫秒|秒|分钟)""").matchEntire(head) ?: return 30
    val value = match.groupValues[1].toIntOrNull() ?: return 30
    return when (match.groupValues[2]) {
        "分钟" -> value * 60
        "毫秒" -> (value / 1000).coerceAtLeast(1)
        else -> value
    }.coerceIn(1, 3600)
}

@Composable
private fun ConditionDeleteButton(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    condition: CommandItem,
    branch: Int?,
    compact: Boolean = false,
) {
    DeleteItemButton(
        label = "删除条件${condition.name}",
        testTag = "delete-item-${condition.id}",
        size = if (compact) 36.dp else 44.dp,
    ) {
        state.removeConditionItemWithUndo(cmd.id, item.id, branch, condition.id)
    }
}

@Composable
private fun ConditionLine(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    branch: Int?,
    condition: CommandItem,
    compact: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
            .editorAction("编辑条件${condition.name}") {
                state.openComponentEditor(cmd.id, CommandSection.CONDITIONS, condition, item.id, branch)
            }
            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(ActionSummary.conditionRowText(condition), Type.Caption, color = C.OnSurfaceVar,
            maxLines = 1, modifier = Modifier.weight(1f))
        ConditionDeleteButton(state, cmd, item, condition, branch, compact)
    }
}

internal sealed interface EditorPanel {
    data object Icons : EditorPanel
    data class Add(val section: CommandSection, val parentId: Long? = null, val branch: Int? = null) : EditorPanel
    data class Move(val sourceId: Long) : EditorPanel
    data object Description : EditorPanel
    data object Variables : EditorPanel
}

@Composable
internal fun StorageErrorNotice(error: String?) {
    if (error != null) T(error, Type.BodySm, color = C.Bad,
        modifier = Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(16.dp))
}

internal val CommandSection.label: String
    get() = when (this) {
        CommandSection.TRIGGERS -> "触发器"
        CommandSection.CONDITIONS -> "条件"
        CommandSection.ACTIONS -> "任务"
    }

// Deliberate whitelist: UI affordances must not become new command identities.
internal val CommandIcons = listOf(
    Ic.Home, Ic.Bolt, Ic.Play, Ic.Bell, Ic.Shield, Ic.Wifi, Ic.Moon, Ic.Battery,
    Ic.Timer, Ic.Location, Ic.Leaf, Ic.Gauge, Ic.Rocket, Ic.Clock, Ic.Phone,
    Ic.Bluetooth, Ic.Message, Ic.Camera, Ic.Tap, Ic.Lock, Ic.Terminal, Ic.Puzzle, Ic.Key,
    Ic.Plane,
)

internal val Ic.editorLabel: String
    get() = when (this) {
        Ic.Home -> "主页"; Ic.Grid -> "网格"; Ic.List -> "列表"; Ic.Settings -> "设置"
        Ic.Bolt -> "闪电"; Ic.Copy -> "复制"; Ic.ChevronRight -> "向右"; Ic.UpDown -> "排序"; Ic.More -> "更多"
        Ic.Variable -> "变量"; Ic.Output -> "输出"
        Ic.ArrowUp -> "上箭头"; Ic.ArrowDown -> "下箭头"; Ic.Play -> "播放"; Ic.Stop -> "停止"
        Ic.Plus -> "添加"; Ic.Bell -> "通知"; Ic.Refresh -> "刷新"; Ic.Shield -> "盾牌"
        Ic.Wifi -> "无线网络"; Ic.Moon -> "月亮"; Ic.Battery -> "电池"; Ic.Timer -> "计时器"
        Ic.Location -> "位置"; Ic.Leaf -> "叶子"; Ic.Gauge -> "仪表"; Ic.Rocket -> "火箭"
        Ic.Clock -> "时钟"; Ic.Phone -> "手机"; Ic.Bluetooth -> "蓝牙"; Ic.Message -> "消息"
        Ic.Camera -> "相机"; Ic.Info -> "信息"; Ic.Search -> "搜索"; Ic.Accessibility -> "无障碍"
        Ic.Tap -> "轻点"; Ic.Back -> "返回"; Ic.Lock -> "锁"; Ic.Terminal -> "终端"
        Ic.Puzzle -> "拼图"; Ic.Key -> "钥匙"; Ic.Pin -> "置顶"; Ic.Edit -> "编辑"
        Ic.Share -> "分享"; Ic.Trash -> "删除"
        Ic.OutputVars -> "输出变量"; Ic.TrashMin -> "删除"; Ic.ArrowRight -> "向右箭头"
        Ic.Close -> "关闭"; Ic.Sun -> "太阳"; Ic.Check -> "对勾"; Ic.Layers -> "层级"; Ic.Archive -> "归档"
        Ic.ChevronUp -> "收起"
        Ic.Plane -> "飞机"; Ic.Link -> "链接"; Ic.Image -> "图片"
        Ic.Globe -> "地球"; Ic.Signal -> "信号"
    }

/** Original press spring, with equivalent keyboard/accessibility activation. */
internal fun Modifier.editorAction(label: String, action: () -> Unit): Modifier =
    // pressable provides role, focus, Enter/Space and the click action; the label is merged onto
    // that same semantics node so tests and screen readers find one actionable button.
    pressable(onClick = action).semantics(mergeDescendants = true) { contentDescription = label }

@Composable
private fun ValidationBanner(state: AppState, cmd: Cmd, issues: List<ValidationIssue>) {
    if (issues.isEmpty()) return
    var expanded by remember(cmd.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().testTag("validation-banner")
            .clip(RoundedRectangle(Corners.Md)).background(C.BadSoft),
    ) {
        Row(
            Modifier.fillMaxWidth().pressable(0.985f) { expanded = !expanded }
                .testTag("validation-banner-toggle")
                .semantics { contentDescription = if (expanded) "收起问题" else "展开问题" }
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineIcon(Ic.Info, C.Bad, 17.dp)
            Spacer(Modifier.width(8.dp))
            T("${issues.size} 个问题", Type.Label, FontWeight.SemiBold, C.Bad, modifier = Modifier.weight(1f))
            LineIcon(if (expanded) Ic.ChevronUp else Ic.ChevronRight, C.Bad, 17.dp)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, bottom = 10.dp)) {
                issues.forEach { issue ->
                    val ownerId = issue.ownerId
                    Row(
                        Modifier.fillMaxWidth()
                            .then(
                                if (ownerId != null) Modifier
                                    .testTag("validation-issue-${ownerId}")
                                    .editorAction("打开问题") { state.openBlockAt(ownerId) }
                                else Modifier
                            )
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        T("•", Type.Caption, color = C.Bad)
                        Spacer(Modifier.width(6.dp))
                        T(issue.text, Type.Caption, color = C.Bad, lineHeight = 17.sp, maxLines = 3,
                            modifier = Modifier.weight(1f))
                        if (ownerId != null) LineIcon(Ic.ChevronRight, C.Bad, 15.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun DescriptionPanel(state: AppState, cmd: Cmd, onDone: () -> Unit) {
    val initial = if (cmd.descriptionEdited) cmd.desc else ""
    var text by remember(cmd.id) { mutableStateOf(initial) }
    val miuixState = key(cmd.id) {
        androidx.compose.foundation.text.input.rememberTextFieldState(initial)
    }
    T("只显示你手写的描述；留空则列表不显示说明。", Type.Caption, color = C.Muted, lineHeight = 17.sp)
    if (AppStyle.current == UiStyle.MIUIX) {
        Box(Modifier.fillMaxWidth()) {
            MiuixTextField(
                state = miuixState,
                modifier = Modifier.fillMaxWidth().testTag("description-editor").imeAutoScroll(),
                singleLine = false,
                minLines = 4,
                maxLines = 5,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm, lineHeight = 20.sp),
                containerColor = C.Tonal,
                insideMargin = androidx.compose.ui.unit.DpSize(12.dp, 12.dp),
                inputTransformation = truncated(500),
            )
            if (miuixState.text.isEmpty()) {
                T(
                    "写下这条指令的说明…",
                    Type.BodySm,
                    color = C.Muted,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    } else {
        BasicTextField(
            text, { text = it.take(500) },
            Modifier.fillMaxWidth().heightIn(min = 104.dp).testTag("description-editor").imeAutoScroll()
                .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(12.dp),
            textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm, lineHeight = 20.sp),
            maxLines = 5,
            cursorBrush = SolidColor(C.Primary),
            decorationBox = { inner ->
                Box {
                    if (text.isEmpty()) T("写下这条指令的说明…", Type.BodySm, color = C.Muted)
                    inner()
                }
            },
        )
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        EditorPill("清空", "清空描述", Modifier.weight(1f)) {
            state.setDescription(cmd.id, "")
            onDone()
        }
        EditorPrimaryPill("完成", "保存描述", Modifier.weight(1f)) {
            val value = if (AppStyle.current == UiStyle.MIUIX) miuixState.text.toString() else text
            state.setDescription(cmd.id, value.trim())
            onDone()
        }
    }
}

@Composable
private fun DeleteItemButton(
    label: String,
    testTag: String,
    size: Dp = 48.dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(size).testTag(testTag)
            // Neutral until the user actually commits a removal; danger colour lives in menus and dialogs.
            .clip(Capsule()).background(C.Tonal)
            .then(
                if (enabled) Modifier.editorAction(label, onClick)
                else Modifier.clearAndSetSemantics { },
            )
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(Ic.TrashMin, C.Muted, if (size < 48.dp) 20.dp else 22.dp)
    }
}

@Composable
private fun ComponentIconBadge(ic: Ic, size: Dp = 34.dp) {
    Box(
        Modifier.size(size).clip(Capsule()).background(C.Tonal),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(ic, C.OnSurfaceVar, 20.dp)
    }
}

@Composable
private fun ItemDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(1.dp).background(C.Divider))
}

@Composable
private fun ConfigItemRow(
    state: AppState,
    cmd: Cmd,
    section: CommandSection,
    item: CommandItem,
    dragging: Boolean = false,
    onMeasuredHeight: (Int) -> Unit = {},
    onDragStart: () -> Unit = {},
    onDrag: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDragPointer: (Float) -> Unit = {},
) {
    val itemMeta = item.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
    // Parameterless triggers/conditions have no parameter page; the row must not advertise one.
    val editable = itemMeta != null && hasParameterPage(itemMeta, section)
    val dragStart = rememberUpdatedState(onDragStart)
    val dragMove = rememberUpdatedState(onDrag)
    val dragEnd = rememberUpdatedState(onDragEnd)
    val dragCancel = rememberUpdatedState(onDragCancel)
    val dragPointer = rememberUpdatedState(onDragPointer)
    var topInRoot by remember { mutableFloatStateOf(0f) }
    val deleteLabel = when (section) {
        CommandSection.TRIGGERS -> "删除触发器${item.name}"
        CommandSection.CONDITIONS -> "删除条件${item.name}"
        CommandSection.ACTIONS -> "删除动作${item.name}"
    }
    Column(
        Modifier.fillMaxWidth().testTag("item-${item.id}")
            .onGloballyPositioned {
                topInRoot = it.positionInRoot().y
                onMeasuredHeight(it.size.height)
            }
            .then(
                if (editable) {
                    Modifier.pointerInput(item.id) {
                        detectTapGestures(onTap = {
                            state.openComponentEditor(cmd.id, section, item)
                        })
                    }
                } else Modifier,
            )
            .pointerInput(item.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { dragStart.value() },
                    onDragEnd = { dragEnd.value() },
                    onDragCancel = { dragCancel.value() },
                    onDrag = { change, amount ->
                        change.consume()
                        dragMove.value(amount.y)
                        dragPointer.value(topInRoot + change.position.y)
                    },
                )
            }
            .then(
                if (editable) {
                    Modifier.semantics {
                        contentDescription = "编辑${item.name}"
                        onClick(label = "编辑") {
                            state.openComponentEditor(cmd.id, section, item)
                            true
                        }
                    }
                } else Modifier,
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ComponentIconBadge(item.ic)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).testTag("item-text-${item.id}")) {
                val titleText = buildString {
                    if (section == CommandSection.CONDITIONS && item.invert) append("非 · ")
                    append(item.name)
                    if (section == CommandSection.CONDITIONS && !item.enabled) append("（已停用）")
                }
                T(
                    titleText,
                    Type.Body,
                    FontWeight.SemiBold,
                    color = if (section == CommandSection.CONDITIONS && !item.enabled) C.Muted else C.OnSurface,
                    maxLines = 1,
                )
                T(
                    itemParameterLabel(section, item),
                    Type.Label,
                    color = if (section == CommandSection.CONDITIONS && !item.enabled) C.Muted else C.OnSurfaceVar,
                    maxLines = parameterSummaryMaxLines(item.typeId),
                )
            }
            val rowHasOutputs = itemMeta != null &&
                itemMeta.kind != com.flowglass.engine.ComponentKind.CONDITION &&
                com.flowglass.engine.OutputCatalog.allOutputs(itemMeta).isNotEmpty()
            if (rowHasOutputs) {
                ActionOutputButton(state, item, enabled = !dragging)
                Spacer(Modifier.width(6.dp))
            }
            DeleteItemButton(
                label = deleteLabel,
                testTag = "delete-item-${item.id}",
                enabled = !dragging,
            ) {
                state.removeItemWithUndo(cmd.id, section, item.id)
            }
        }
        if (itemMeta?.comingSoon == true) {
            T("即将支持，暂不会自动运行", Type.Caption, color = C.Mid)
        }
    }
}

/** Trigger/condition list with the same long-press reorder as action siblings. */
@Composable
private fun ConfigItemList(
    state: AppState,
    cmd: Cmd,
    section: CommandSection,
    items: List<CommandItem>,
    onDragPointer: (Float) -> Unit = {},
) {
    var preview by remember(items) { mutableStateOf<List<Long>?>(null) }
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var startIndex by remember { mutableIntStateOf(0) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val offset = remember { Animatable(0f) }
    val heights = remember { mutableMapOf<Long, Int>() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val gap = with(density) { 0.dp.toPx() }
    val dragShape = RoundedRectangle(Corners.Md)
    val isMiuix = AppStyle.current == UiStyle.MIUIX
    val dragShadow = with(density) { if (isMiuix) 3.dp.toPx() else 10.dp.toPx() }
    val shown = preview?.let { ids -> ids.mapNotNull { id -> items.firstOrNull { it.id == id } } } ?: items

    fun movePreview(id: Long, direction: Int) {
        val order = (preview ?: items.map { it.id }).toMutableList()
        val from = order.indexOf(id)
        val to = from + direction
        if (from >= 0 && to in order.indices) {
            order[from] = order[to]
            order[to] = id
            preview = order
        }
    }

    Column(Modifier.fillMaxWidth()) {
        shown.forEachIndexed { index, item ->
            if (index > 0) ItemDivider()
            key(item.id) {
                val isDragging = draggingId == item.id
                Box(
                    Modifier.fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            if (isDragging) {
                                translationY = offset.value
                                scaleX = 1.01f
                                scaleY = 1.01f
                                shape = dragShape
                                clip = true
                                shadowElevation = dragShadow
                            }
                        }
                        .then(
                            if (isDragging) {
                                Modifier.background(C.Card, dragShape)
                                    .then(if (isMiuix) Modifier.border(1.dp, C.Divider, dragShape) else Modifier)
                            } else Modifier.animatePlacement(),
                        ),
                ) {
                    ConfigItemRow(
                        state = state, cmd = cmd, section = section, item = item,
                        dragging = isDragging,
                        onMeasuredHeight = { heights[item.id] = it },
                        onDragPointer = onDragPointer,
                        onDragStart = {
                            if (draggingId == null) {
                                draggingId = item.id
                                startIndex = items.indexOfFirst { it.id == item.id }
                                preview = items.map { it.id }
                                dragY = 0f
                                scope.launch { offset.snapTo(0f) }
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDrag = { dy ->
                            if (draggingId == item.id) {
                                dragY += dy
                                val step = (heights[item.id]?.toFloat() ?: 72f) + gap
                                while (dragY > step / 2f && (preview?.indexOf(item.id) ?: 0) < shown.lastIndex) {
                                    movePreview(item.id, 1)
                                    dragY -= step
                                }
                                while (dragY < -step / 2f && (preview?.indexOf(item.id) ?: 0) > 0) {
                                    movePreview(item.id, -1)
                                    dragY += step
                                }
                                scope.launch { offset.snapTo(dragY) }
                            }
                        },
                        onDragEnd = {
                            if (draggingId == item.id) {
                                val target = preview?.indexOf(item.id) ?: startIndex
                                if (target != startIndex) {
                                    state.moveItemTo(cmd.id, section, item.id, target)
                                }
                                preview = null
                                dragY = 0f
                                scope.launch {
                                    offset.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                                    if (draggingId == item.id) draggingId = null
                                }
                            }
                        },
                        onDragCancel = {
                            preview = null
                            dragY = 0f
                            scope.launch {
                                offset.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                                if (draggingId == item.id) draggingId = null
                            }
                        },
                    )
                    if (isDragging) {
                        Box(
                            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                .padding(horizontal = 16.dp).height(2.dp)
                                .clip(Capsule()).background(C.Primary),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(text: String, color: androidx.compose.ui.graphics.Color, background: androidx.compose.ui.graphics.Color, onDismiss: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(background).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        T(text, Type.Caption, color = color, lineHeight = 17.sp, modifier = Modifier.weight(1f))
        if (onDismiss != null) EditorIconButton(Ic.Close, "关闭提示") { onDismiss() }
    }
}

@Composable
internal fun VariablePanel(state: AppState, cmd: Cmd) {
    val locals = state.localsOf(cmd.id)
    val globals = state.engineGlobals.toSortedMap()
    var addingLocal by remember(cmd.id) { mutableStateOf(false) }
    var addingGlobal by remember(cmd.id) { mutableStateOf(false) }

    T("指令变量", Type.Body, FontWeight.SemiBold)
    T("只在这条指令里有效，运行结束后写回初始值。", Type.Caption, color = C.Muted)
    locals.forEachIndexed { index, variable ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        key(variable.name) {
            VariableRow(
                name = variable.name,
                scope = com.flowglass.engine.VariableScope.LOCAL,
                value = variable.initial.toString().trim('"'),
                onRename = { nextName ->
                    val invalid = VariableCatalog.validateName(
                        state, nextName, cmd.id, com.flowglass.engine.VariableScope.LOCAL,
                        ignoreOwner = cmd.id,
                        ignoreName = variable.name,
                    )
                    if (invalid != null) invalid
                    else if (!state.renameVariable(cmd.id, variable.name, nextName, com.flowglass.engine.VariableScope.LOCAL)) {
                        "改名未执行：存在无法安全判定的引用，请先手动消歧后重试"
                    } else null
                },
                onValue = { state.setLocal(cmd.id, variable.name, it, variable.type) },
                onDelete = { state.removeLocal(cmd.id, variable.name) },
            )
        }
    }
    if (addingLocal) {
        AddVariableRow(
            nameTag = "new-local-var-name",
            valueTag = "new-local-var-value",
            cancelLabel = "取消添加指令变量",
            confirmLabel = "确认添加指令变量",
            onCancel = { addingLocal = false },
            onConfirm = { name, value ->
                val invalid = VariableCatalog.validateName(
                    state, name, cmd.id, com.flowglass.engine.VariableScope.LOCAL,
                )
                if (invalid != null) {
                    invalid
                } else {
                    state.createVariable(com.flowglass.engine.VariableScope.LOCAL, cmd.id, name, "text", "", value)
                    addingLocal = false
                    null
                }
            },
        )
    } else {
        EditorPill("＋指令变量", "添加指令变量") { addingLocal = true }
    }
    Spacer(Modifier.height(6.dp))
    T("全局变量", Type.Body, FontWeight.SemiBold)
    T("所有指令共用；运行成功或失败都会写回，手动停止不写。", Type.Caption, color = C.Muted)
    globals.entries.forEachIndexed { index, (name, json) ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        key(name) {
            VariableRow(
                name = name,
                scope = com.flowglass.engine.VariableScope.GLOBAL,
                value = json.toString().trim('"'),
                onRename = { nextName ->
                    val invalid = VariableCatalog.validateName(
                        state, nextName, null, com.flowglass.engine.VariableScope.GLOBAL,
                        ignoreName = name,
                    )
                    if (invalid != null) invalid
                    else if (!state.renameVariable(null, name, nextName, com.flowglass.engine.VariableScope.GLOBAL)) {
                        "改名未执行：存在无法安全判定的引用，请先手动消歧后重试"
                    } else null
                },
                onValue = { state.setGlobal(name, it) },
                onDelete = { state.removeGlobal(name) },
            )
        }
    }
    if (addingGlobal) {
        AddVariableRow(
            nameTag = "new-global-var-name",
            valueTag = "new-global-var-value",
            cancelLabel = "取消添加全局变量",
            confirmLabel = "确认添加全局变量",
            onCancel = { addingGlobal = false },
            onConfirm = { name, value ->
                val invalid = VariableCatalog.validateName(
                    state, name, null, com.flowglass.engine.VariableScope.GLOBAL,
                )
                if (invalid != null) {
                    invalid
                } else {
                    state.createVariable(com.flowglass.engine.VariableScope.GLOBAL, null, name, "text", "", value)
                    addingGlobal = false
                    null
                }
            },
        )
    } else {
        EditorPill("＋全局变量", "添加全局变量") { addingGlobal = true }
    }
    Spacer(Modifier.height(6.dp))
    T("点击变量名即可复制；参数里写 {rule.名字}（当前指令）或 {global.名字}（全局）。",
        Type.Caption, color = C.Muted, lineHeight = 17.sp)
}

@Composable
private fun VariableRow(
    name: String,
    scope: com.flowglass.engine.VariableScope,
    value: String,
    onRename: (String) -> String?,
    onValue: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var editing by remember(name) { mutableStateOf(false) }
    var draftName by remember(name) { mutableStateOf(name) }
    var error by remember(name) { mutableStateOf<String?>(null) }
    val fullToken = when (scope) {
        com.flowglass.engine.VariableScope.LOCAL -> "{rule.$name}"
        com.flowglass.engine.VariableScope.GLOBAL -> "{global.$name}"
        else -> "{$name}"
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (editing) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VariableField(
                    value = draftName,
                    placeholder = "变量名",
                    tag = "variable-name-$name",
                    modifier = Modifier.weight(1f),
                ) {
                    draftName = it
                    error = null
                }
                VariableRowIconButton(Ic.Check, "保存变量名$name") {
                    val trimmed = draftName.trim()
                    if (trimmed == name) {
                        editing = false
                        error = null
                    } else {
                        val issue = onRename(trimmed)
                        if (issue != null) error = issue else {
                            error = null
                            editing = false
                        }
                    }
                }
                VariableRowIconButton(Ic.Close, "取消修改变量名$name", tint = C.Muted) {
                    draftName = name
                    error = null
                    editing = false
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VariableTokenCopyBar(
                    token = fullToken,
                    tag = "variable-token-$name",
                    modifier = Modifier.weight(1f),
                ) { copyVariableToken(context, fullToken) }
                VariableRowIconButton(
                    ic = Ic.Edit,
                    label = "修改变量名$name",
                    modifier = Modifier.testTag("variable-edit-$name"),
                ) {
                    draftName = name
                    error = null
                    editing = true
                }
                VariableRowIconButton(
                    ic = Ic.TrashMin,
                    label = "删除变量$name",
                    tint = C.Muted,
                ) { onDelete() }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            T("初始值", Type.Caption, color = C.Muted)
            VariableField(
                value = value,
                placeholder = "值",
                tag = "variable-value-$name",
                modifier = Modifier.weight(1f),
                onValue = onValue,
            )
        }
        error?.let { T(it, Type.Caption, color = C.Bad) }
    }
}

@Composable
private fun AddVariableRow(
    nameTag: String,
    valueTag: String,
    cancelLabel: String,
    confirmLabel: String,
    onCancel: () -> Unit,
    onConfirm: (String, String) -> String?,
) {
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VariableField(
                value = name,
                placeholder = "输入变量名",
                tag = nameTag,
                modifier = Modifier.weight(0.45f),
            ) {
                name = it
                error = null
            }
            VariableField(
                value = value,
                placeholder = "初始值",
                tag = valueTag,
                modifier = Modifier.weight(0.55f),
            ) {
                value = it
            }
        }
        error?.let { T(it, Type.Caption, color = C.Bad) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorPill("取消", cancelLabel, Modifier.weight(1f), action = onCancel)
            EditorPrimaryPill("添加", confirmLabel, Modifier.weight(1f)) {
                error = onConfirm(name.trim(), value)
            }
        }
    }
}

@Composable
private fun VariableField(
    value: String,
    placeholder: String,
    tag: String,
    modifier: Modifier = Modifier,
    onValue: (String) -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        Box(modifier, contentAlignment = Alignment.CenterStart) {
            MiuixTextField(
                value, onValue,
                Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
                singleLine = true,
                placeholder = null,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Label),
                containerColor = C.Tonal,
                insideMargin = androidx.compose.ui.unit.DpSize(10.dp, 8.dp),
            )
            if (value.isEmpty()) {
                T(placeholder, Type.Label, color = C.Muted, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp))
            }
        }
    } else {
        BasicTextField(
            value, onValue,
            modifier.testTag(tag).imeAutoScroll().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(8.dp),
            textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Label),
            singleLine = true,
            cursorBrush = SolidColor(C.Primary),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) T(placeholder, Type.Label, color = C.Muted, maxLines = 1)
                    inner()
                }
            },
        )
    }
}

/** The "..." menu on every step: order changes plus in/out of the enclosing block. */
@Composable
private fun EditorRunButton(
    exec: Int,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    onClick: () -> Unit,
    onStop: (() -> Unit)?,
) {
    val running = exec == 1 && onStop != null
    val label = when {
        running -> "停止"
        exec == 2 -> "完成"
        exec == 3 -> "失败"
        else -> "运行"
    }
    val bg by animateColorAsState(
        when {
            running -> C.Bad
            exec == 2 -> C.GoodSoft
            exec == 3 -> C.Bad
            else -> C.Primary
        }, effect(), label = "headerRunBg",
    )
    val fg = if (exec == 2) C.GoodText else C.OnPrimary
    Box(
        modifier.height(TopBarControlTouch)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = label
                onClick(label = label) {
                    if (running) onStop?.invoke() else onClick()
                    true
                }
            }
            .pressable(0.9f) { if (running) onStop?.invoke() else onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(height).clip(Capsule()).background(bg)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LineIcon(
                    when {
                        running -> Ic.Stop
                        // Completed reads as a check; failed as information, so the state is legible at a glance.
                        exec == 2 -> Ic.Check
                        exec == 3 -> Ic.Info
                        else -> Ic.Play
                    },
                    fg, 16.dp,
                    modifier = if (!running && exec == 0) Modifier.testTag("editor-execute-play") else Modifier,
                )
                Spacer(Modifier.width(4.dp))
                T(label, Type.Label, FontWeight.SemiBold, fg, maxLines = 1)
            }
        }
    }
}

@Composable
private fun DeleteCommandDialog(title: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(C.ScrimSubtle)
                .pointerInput(Unit) { detectTapGestures { onCancel() } },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp).fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Card)).background(C.Card).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("删除指令？", Type.Section, FontWeight.Bold)
                T("「$title」删除后可在提示条撤销。", Type.BodySm, color = C.OnSurfaceVar, lineHeight = 20.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(Capsule()).background(C.Tonal)
                            .editorAction("取消删除") { onCancel() }.padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) { T("取消", Type.BodySm, FontWeight.SemiBold, maxLines = 1) }
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(Capsule()).background(C.Bad)
                            .editorAction("确认删除") { onConfirm() }.padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) { T("删除", Type.BodySm, FontWeight.SemiBold, C.OnBad, maxLines = 1) }
                }
            }
        }
    }
}

private fun shareCommand(context: Context, cmd: Cmd) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, commandShareText(cmd))
    runCatching {
        context.startActivity(Intent.createChooser(send, "分享指令").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun ActionDeleteButton(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    compact: Boolean = false,
    enabled: Boolean = true,
) {
    DeleteItemButton(
        label = "删除动作${item.name}",
        testTag = "delete-item-${item.id}",
        size = if (compact) 40.dp else 48.dp,
        enabled = enabled,
    ) {
        state.removeActionItemWithUndo(cmd.id, item.id)
    }
}

@Composable
private fun ActionOutputButton(
    state: AppState,
    item: CommandItem,
    compact: Boolean = false,
    enabled: Boolean = true,
) {
    val size = if (compact) 40.dp else 48.dp
    Box(
        Modifier.size(size).testTag("output-item-${item.id}")
            // Secondary affordance: blue marks the output action without competing with delete.
            .clip(Capsule()).background(C.PrimarySoft)
            .then(
                if (enabled) Modifier.editorAction("配置输出变量${item.name}") { state.outputItemId = item.id }
                else Modifier.clearAndSetSemantics { },
            )
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(Ic.OutputVars, C.Primary, if (size < 48.dp) 20.dp else 22.dp)
    }
}

/** Shared by the block add menu and the component picker; returns the new condition id. */
internal fun addConditionFromBlockMenu(
    state: AppState,
    cmdId: Long,
    parentId: Long?,
    branch: Int?,
    option: CommandOption,
): Long? {
    val command = state.find(cmdId) ?: return null
    if (parentId == null) {
        state.addItem(cmdId, CommandSection.CONDITIONS, option)
        return state.find(cmdId)?.conditions?.lastOrNull()?.id
    }
    state.addConditionItem(cmdId, parentId, branch, option)
    val parent = command.actions.findItem(parentId) ?: return null
    return when {
        branch == null -> parent.conditions.lastOrNull()
        else -> parent.branches.getOrNull(branch)?.conditions?.lastOrNull()
    }?.id
}

/** One compact add button at the end of a block or branch. The menu is the only place where
 * a block's allowed additions are listed, so narrow screens never have to fit four pills. */
@Composable
private fun BlockAddButton(
    label: String,
    tag: String,
    entries: List<AddMenuEntry>,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val anchor = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    Box(modifier) {
        EditorPill(
            "添加", label,
            Modifier.testTag(tag).trackMenuAnchor(anchor, open),
        ) {
            if (entries.size == 1) entries.single().action() else if (entries.size > 1) open = true
        }
        if (open && entries.size > 1) {
            AnchoredMenu(
                anchor = anchor.value,
                onDismiss = { open = false },
                items = entries.map { entry ->
                    MenuItemSpec(entry.label) {
                        open = false
                        entry.action()
                    }
                },
            )
        }
    }
}

@Composable
internal fun EditorIconButton(
    ic: Ic,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    action: () -> Unit,
) {
    Box(modifier.size(size).clip(Capsule()).background(C.Card).editorAction(label, action),
        contentAlignment = Alignment.Center) {
        LineIcon(ic, C.OnSurface, if (size < 48.dp) 20.dp else 22.dp)
    }
}

private const val MaxIndentLevels = 3
private val IndentStep = 10.dp

private fun childIndent(depth: Int) = if (depth < MaxIndentLevels) IndentStep else 0.dp

/**
 * Siblings of one action list. Dragging only edits a local id order; AppState is touched once on
 * release so undo records a single move and nothing is persisted on every drag delta.
 */
@Composable
private fun ActionList(
    state: AppState,
    cmd: Cmd,
    items: List<CommandItem>,
    depth: Int,
    parentId: Long?,
    branch: Int?,
    onPanel: (EditorPanel) -> Unit,
    cards: Boolean = false,
    flat: Boolean = false,
    onOpenBlock: (Long) -> Unit = {},
    onDragPointer: (Float) -> Unit = {},
) {
    var preview by remember(items) { mutableStateOf<List<Long>?>(null) }
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var startIndex by remember { mutableIntStateOf(0) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val offset = remember { Animatable(0f) }
    val heights = remember { mutableMapOf<Long, Int>() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val gap = with(density) { (if (flat) 0.dp else 8.dp).toPx() }
    val dragShape = RoundedRectangle(Corners.Md)
    val isMiuix = AppStyle.current == UiStyle.MIUIX
    val dragShadow = with(density) { if (isMiuix) 3.dp.toPx() else 10.dp.toPx() }
    val shown = preview?.let { ids -> ids.mapNotNull { id -> items.firstOrNull { it.id == id } } } ?: items

    fun movePreview(id: Long, direction: Int) {
        val order = (preview ?: items.map { it.id }).toMutableList()
        val from = order.indexOf(id)
        val to = from + direction
        if (from >= 0 && to in order.indices) {
            order[from] = order[to]
            order[to] = id
            preview = order
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = if (flat) Arrangement.Top else Arrangement.spacedBy(8.dp)) {
        shown.forEachIndexed { index, item ->
            if (flat && index > 0) ItemDivider()
            key(item.id) {
                val isDragging = draggingId == item.id
                Box(
                    Modifier.fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            if (isDragging) {
                                translationY = offset.value
                                scaleX = 1.01f
                                scaleY = 1.01f
                                shape = dragShape
                                clip = true
                                shadowElevation = dragShadow
                            }
                        }
                        .then(
                            if (isDragging) {
                                Modifier.background(C.Card, dragShape)
                                    .then(if (isMiuix) Modifier.border(1.dp, C.Divider, dragShape) else Modifier)
                            } else Modifier.animatePlacement(),
                        ),
                ) {
                    ActionTreeRow(
                        state = state, cmd = cmd, item = item, depth = depth,
                        index = index, lastIndex = shown.lastIndex,
                        parentId = parentId, branch = branch,
                        flat = flat,
                        dragging = isDragging,
                        onDragPointer = onDragPointer,
                        onMeasuredHeight = { heights[item.id] = it },
                        onDragStart = {
                            if (draggingId == null) {
                                draggingId = item.id
                                startIndex = items.indexOfFirst { it.id == item.id }
                                preview = items.map { it.id }
                                dragY = 0f
                                scope.launch { offset.snapTo(0f) }
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDrag = { dy ->
                            if (draggingId == item.id) {
                                dragY += dy
                                val step = (heights[item.id]?.toFloat() ?: 72f) + gap
                                while (dragY > step / 2f && (preview?.indexOf(item.id) ?: 0) < shown.lastIndex) {
                                    movePreview(item.id, 1)
                                    dragY -= step
                                }
                                while (dragY < -step / 2f && (preview?.indexOf(item.id) ?: 0) > 0) {
                                    movePreview(item.id, -1)
                                    dragY += step
                                }
                                scope.launch { offset.snapTo(dragY) }
                            }
                        },
                        onDragEnd = {
                            if (draggingId == item.id) {
                                val target = preview?.indexOf(item.id) ?: startIndex
                                if (target != startIndex) {
                                    state.moveStepTo(cmd.id, parentId, branch, item.id, target)
                                }
                                preview = null
                                dragY = 0f
                                scope.launch {
                                    offset.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                                    if (draggingId == item.id) draggingId = null
                                }
                            }
                        },
                        onDragCancel = {
                            preview = null
                            dragY = 0f
                            scope.launch {
                                offset.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                                if (draggingId == item.id) draggingId = null
                            }
                        },
                        onPanel = onPanel,
                        cards = cards,
                        onOpenBlock = onOpenBlock,
                    )
                    if (isDragging) {
                        Box(
                            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                .padding(horizontal = 16.dp).height(2.dp)
                                .clip(Capsule()).background(C.Primary),
                        )
                    }
                }
            }
        }
    }
}

/** A block is a card on its parent page; its children live on a separate page. */
@Composable
private fun BlockCardRow(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    index: Int,
    lastIndex: Int,
    parentId: Long?,
    branch: Int?,
    compact: Boolean,
    onMeasuredHeight: (Int) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onPanel: (EditorPanel) -> Unit,
    onOpenBlock: (Long) -> Unit,
) {
    val issueCount = state.blockValidationIssues(cmd, item.id).size
    val summary = ActionSummary.summarize(item, item.conditions.size + item.children.size, true)
    val preview = ActionSummary.blockPreview(item)
    val dragStart = rememberUpdatedState(onDragStart)
    val dragMove = rememberUpdatedState(onDrag)
    val dragEnd = rememberUpdatedState(onDragEnd)
    val dragCancel = rememberUpdatedState(onDragCancel)
    val rowPadding = if (compact) 10.dp else 14.dp
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().onGloballyPositioned { onMeasuredHeight(it.size.height) }
                .testTag("block-card-${item.id}")
                .clip(RoundedRectangle(Corners.Card)).background(C.Tonal).padding(rowPadding)
                .pointerInput(item.id) {
                    detectTapGestures(onTap = { onOpenBlock(item.id) })
                }
                .pointerInput(item.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragStart.value() },
                        onDragEnd = { dragEnd.value() },
                        onDragCancel = { dragCancel.value() },
                        onDrag = { change, amount -> change.consume(); dragMove.value(amount.y) },
                    )
                }
                .semantics {
                    contentDescription = "打开${item.name}块"
                    onClick(label = "打开块") { onOpenBlock(item.id); true }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineIcon(item.ic, if (item.enabled) C.OnSurfaceVar else C.Muted, if (compact) 20.dp else 24.dp)
            Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
            Column(Modifier.weight(1f).testTag("action-text-${item.id}"), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val titleText = if (item.enabled) item.name else "${item.name}（已停用）"
                    T(titleText, Type.CardTitle, FontWeight.SemiBold, color = if (item.enabled) C.OnSurface else C.Muted, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    T("块", Type.Caption, FontWeight.SemiBold, C.Muted)
                }
                T(summary, Type.Label, color = if (item.enabled) C.OnSurfaceVar else C.Muted, maxLines = 2)
                T(preview, Type.Caption, color = C.Muted, maxLines = 1)
                if (issueCount > 0) T("块内有 $issueCount 个问题", Type.Caption, color = C.Bad, maxLines = 1)
            }
            Spacer(Modifier.width(4.dp))
            LineIcon(Ic.ChevronRight, C.Muted, 18.dp)
            Spacer(Modifier.width(2.dp))
            ActionDeleteButton(state, cmd, item, compact)
        }
    }
}

/**
 * One task step and everything nested in it.
 *
 * C1 keeps this deliberately plain: indent + move/delete + "add step/condition" buttons. C2 adds
 * folding, drag and the validation banner on top of the same tree.
 */
@Composable
private fun ActionTreeRow(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    depth: Int,
    index: Int,
    lastIndex: Int,
    parentId: Long?,
    branch: Int?,
    onMeasuredHeight: (Int) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onPanel: (EditorPanel) -> Unit,
    cards: Boolean = false,
    flat: Boolean = false,
    dragging: Boolean = false,
    onDragPointer: (Float) -> Unit = {},
    onOpenBlock: (Long) -> Unit = {},
) {
    val meta = item.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
    val block = meta?.block
    val hasOutputs = meta != null &&
        meta.kind != com.flowglass.engine.ComponentKind.CONDITION &&
        com.flowglass.engine.OutputCatalog.allOutputs(meta).isNotEmpty()
    val container = block == com.flowglass.engine.BlockKind.IF ||
        block == com.flowglass.engine.BlockKind.LOOP ||
        block == com.flowglass.engine.BlockKind.WAIT ||
        block == com.flowglass.engine.BlockKind.FOREACH ||
        block == com.flowglass.engine.BlockKind.SWITCH
    val nested = item.conditions.size + item.children.size +
        item.branches.sumOf { it.children.size + it.conditions.size }
    val open = !item.collapsed
    val timesLoop = block == com.flowglass.engine.BlockKind.LOOP &&
        item.parameter.substringBefore('|') in listOf("按次数", "times")
    // pointerInput keeps its first lambda; read the latest callbacks so a recomposed sibling
    // order is visible during a long drag.
    val dragStart = rememberUpdatedState(onDragStart)
    val dragMove = rememberUpdatedState(onDrag)
    val dragEnd = rememberUpdatedState(onDragEnd)
    val dragCancel = rememberUpdatedState(onDragCancel)
    val dragPointer = rememberUpdatedState(onDragPointer)
    var topInRoot by remember { mutableFloatStateOf(0f) }
    val hint = state.validationIssues(cmd).firstOrNull { it.contains("「${item.name}」") }
    // 360dp-class phones already crowd two 48dp buttons; below 360dp the row must compact so the
    // delete button never leaves the card.
    val compact = LocalConfiguration.current.screenWidthDp < 360
    val rowPadding = if (compact) 8.dp else 12.dp
    if (cards && container) {
        BlockCardRow(
            state = state, cmd = cmd, item = item, index = index, lastIndex = lastIndex,
            parentId = parentId, branch = branch, compact = compact,
            onMeasuredHeight = onMeasuredHeight, onDragStart = onDragStart,
            onDrag = onDrag, onDragEnd = onDragEnd, onDragCancel = onDragCancel,
            onPanel = onPanel, onOpenBlock = onOpenBlock,
        )
        return
    }
    Column(Modifier.fillMaxWidth().onGloballyPositioned {
            topInRoot = it.positionInRoot().y
            onMeasuredHeight(it.size.height)
        },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .testTag("action-item-${item.id}")
                .then(
                    if (flat) Modifier
                    else Modifier.clip(RoundedRectangle(Corners.Md)).background(C.Tonal),
                )
                .padding(if (flat) 12.dp else rowPadding)
                // Tap opens the parameter page; the drag detector only starts after a 300 ms
                // hold, and a scroll gesture cancels the tap because the list consumes it.
                .pointerInput(item.id) {
                    detectTapGestures(onTap = {
                        state.openComponentEditor(cmd.id, CommandSection.ACTIONS, item, parentId, branch)
                    })
                }
                .pointerInput(item.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragStart.value() },
                        onDragEnd = { dragEnd.value() },
                        onDragCancel = { dragCancel.value() },
                        onDrag = { change, amount ->
                            change.consume()
                            dragMove.value(amount.y)
                            dragPointer.value(topInRoot + change.position.y)
                        },
                    )
                }
                .semantics {
                    contentDescription = "编辑${item.name}"
                    onClick(label = "编辑") {
                        state.openComponentEditor(cmd.id, CommandSection.ACTIONS, item, parentId, branch)
                        true
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (container && nested > 0) {
                Box(Modifier.size(if (compact) 32.dp else 40.dp).clip(Capsule()).background(C.Card)
                    .editorAction(if (open) "折叠${item.name}" else "展开${item.name}") {
                        state.toggleCollapsed(cmd.id, item.id)
                    }, contentAlignment = Alignment.Center) {
                    LineIcon(Ic.ChevronRight, C.OnSurface, if (compact) 18.dp else 20.dp,
                        modifier = Modifier.rotate(if (open) 90f else 0f))
                }
                Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
            }
            if (flat) ComponentIconBadge(item.ic) else LineIcon(item.ic, if (item.enabled) C.OnSurfaceVar else C.Muted, if (compact) 18.dp else 22.dp)
            Spacer(Modifier.width(if (compact) 6.dp else 10.dp))
            Column(
                Modifier.weight(1f).then(if (compact) Modifier else Modifier.widthIn(min = 120.dp))
                    .testTag("action-text-${item.id}"),
            ) {
                if (depth >= MaxIndentLevels) T("第 ${depth + 1} 级", Type.Caption, color = C.Muted, maxLines = 1)
                val titleText = if (item.enabled) item.name else "${item.name}（已停用）"
                val lastStep = state.lastRunSteps[cmd.id]?.get(item.id)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    T(
                        titleText,
                        Type.Body,
                        FontWeight.SemiBold,
                        color = if (item.enabled) C.OnSurface else C.Muted,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.onError != com.flowglass.engine.OnError.STOP) {
                        val errLabel = when (item.onError) {
                            com.flowglass.engine.OnError.CONTINUE -> "忽略错误"
                            com.flowglass.engine.OnError.RETRY -> "重试1次"
                            com.flowglass.engine.OnError.STOP -> ""
                        }
                        Box(
                            Modifier.clip(Capsule()).background(C.Tonal)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            T(errLabel, Type.Caption, color = C.Muted, maxLines = 1)
                        }
                    }
                    if (lastStep != null) {
                        val (stepBg, stepFg, stepLabel) = when (lastStep.status) {
                            com.flowglass.demo.system.exec.StepStatus.SUCCESS ->
                                Triple(C.GoodSoft, C.GoodText, "✓ ${lastStep.durationMs}ms")
                            com.flowglass.demo.system.exec.StepStatus.FAILURE ->
                                Triple(C.BadSoft, C.Bad, "✗ 失败")
                            com.flowglass.demo.system.exec.StepStatus.SKIPPED ->
                                Triple(C.Tonal, C.Muted, "跳过")
                        }
                        Box(
                            Modifier.clip(Capsule()).background(stepBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            T(stepLabel, Type.Caption, FontWeight.SemiBold, stepFg, maxLines = 1)
                        }
                    }
                }
                val summary = ActionSummary.summarize(item, nested, open)
                T(summary, Type.Label, color = if (item.enabled) C.OnSurfaceVar else C.Muted, maxLines = 2)
                if (lastStep?.status == com.flowglass.demo.system.exec.StepStatus.FAILURE && lastStep.detail.isNotBlank()) {
                    T(lastStep.detail, Type.Caption, color = C.Bad, maxLines = 2)
                }
                hint?.let { T(it, Type.Caption, color = C.Bad, maxLines = 1) }
            }
            Spacer(Modifier.width(if (compact) 2.dp else 4.dp))
            if (hasOutputs) {
                ActionOutputButton(state, item, compact, enabled = !dragging)
                Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
            }
            ActionDeleteButton(state, cmd, item, compact, enabled = !dragging)
        }
        if (open) {
            item.conditions.forEach { condition ->
                Row(Modifier.fillMaxWidth().padding(start = 10.dp).clip(RoundedRectangle(Corners.Md))
                    .background(C.Card)
                    .editorAction("编辑条件${condition.name}") {
                        state.openComponentEditor(cmd.id, CommandSection.CONDITIONS, condition, item.id, null)
                    }
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    T("条件", Type.Caption, color = C.Muted)
                    Spacer(Modifier.width(8.dp))
                    T(ActionSummary.conditionRowText(condition),
                        Type.Caption, color = C.OnSurfaceVar, maxLines = 1, modifier = Modifier.weight(1f))
                    ConditionDeleteButton(state, cmd, item, condition, null, compact)
                }
            }
            if (timesLoop && item.conditions.isNotEmpty()) {
                T("按次数循环不会使用这些条件；需要条件循环请切换方式。", Type.Caption, color = C.Mid,
                    modifier = Modifier.padding(start = 16.dp))
            }
            if (item.children.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().drawBehind {
                        val rails = if (depth >= MaxIndentLevels) 3 else 1
                        repeat(rails) { rail ->
                            val x = (1 + rail * 3).dp.toPx()
                            drawLine(C.Divider, androidx.compose.ui.geometry.Offset(x, 0f),
                                androidx.compose.ui.geometry.Offset(x, size.height), 2.dp.toPx())
                        }
                    }.padding(start = childIndent(depth)),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionList(state, cmd, item.children, depth + 1, item.id, null, onPanel,
                        cards = cards, flat = false, onOpenBlock = onOpenBlock,
                        onDragPointer = onDragPointer)
                }
            }
            item.branches.forEachIndexed { branchIndex, branch ->
                if (block == com.flowglass.engine.BlockKind.IF && branch.conditions.isNotEmpty()) return@forEachIndexed
                Column(Modifier.fillMaxWidth().padding(start = childIndent(depth)), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val branchTitle = if (block == com.flowglass.engine.BlockKind.SWITCH) {
                            branch.caseValue.ifBlank { "默认分支" }
                        } else "否则"
                        T(branchTitle, Type.Caption, color = C.Mid, modifier = Modifier.weight(1f))
                        EditorIconButton(Ic.Close, "删除分支${branchIndex + 1}") {
                            state.removeBranch(cmd.id, item.id, branchIndex)
                        }
                    }
                    branch.conditions.forEach { condition ->
                        Row(Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card)
                            .editorAction("编辑条件${condition.name}") {
                                state.openComponentEditor(cmd.id, CommandSection.CONDITIONS, condition, item.id, branchIndex)
                            }.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            T(ActionSummary.conditionRowText(condition), Type.Caption, color = C.OnSurfaceVar,
                                maxLines = 1, modifier = Modifier.weight(1f))
                            ConditionDeleteButton(state, cmd, item, condition, branchIndex, compact)
                        }
                    }
                    ActionList(state, cmd, branch.children, depth + 1, item.id, branchIndex, onPanel,
                        cards = cards, flat = false, onOpenBlock = onOpenBlock,
                        onDragPointer = onDragPointer)
                    BlockAddButton(
                        label = "向该分支添加内容",
                        tag = "branch-add-${item.id}-$branchIndex",
                        entries = branchAddActions().map { add ->
                            AddMenuEntry(add.label) {
                                when (add.kind) {
                                    AddActionKind.STEP -> onPanel(EditorPanel.Add(CommandSection.ACTIONS, item.id, branchIndex))
                                    AddActionKind.CONDITION -> onPanel(EditorPanel.Add(CommandSection.CONDITIONS, item.id, branchIndex))
                                    AddActionKind.ELSE -> Unit
                                }
                            }
                        },
                    )
                }
            }
            when (block) {
                com.flowglass.engine.BlockKind.IF,
                com.flowglass.engine.BlockKind.LOOP,
                com.flowglass.engine.BlockKind.WAIT,
                com.flowglass.engine.BlockKind.FOREACH,
                com.flowglass.engine.BlockKind.SWITCH -> {
                    BlockAddButton(
                        label = "向${item.name}添加内容",
                        tag = "block-add-${item.id}",
                        entries = blockAddActions(block, timesLoop, item.branches).map { add ->
                            AddMenuEntry(add.label) {
                                when (add.kind) {
                                    AddActionKind.STEP -> onPanel(EditorPanel.Add(CommandSection.ACTIONS, item.id))
                                    AddActionKind.CONDITION -> onPanel(EditorPanel.Add(CommandSection.CONDITIONS, item.id))
                                    AddActionKind.ELSE -> if (block == com.flowglass.engine.BlockKind.SWITCH) {
                                        state.addCaseBranch(cmd.id, item.id, "")
                                    } else {
                                        state.addBranch(cmd.id, item.id, withCondition = false)
                                    }
                                }
                            }
                        },
                    )
                }
                else -> Unit
            }
        }
    }
}

/**
 * 折叠式进阶选项卡片：默认收起并在副标题汇总当前策略，展开后展示执行位置、触发器匹配与重复触发策略。
 * Miuix 模式下使用原生 `BasicComponent` + `WindowSpinnerPreference` / `WindowDropdownPreference`
 * 列表行布局；液态玻璃模式保持卡片与分段控件。
 */
@Composable
private fun AdvancedOptionsCard(state: AppState, cmd: Cmd, staggerIndex: Int) {
    var expanded by remember(cmd.id) { mutableStateOf(false) }
    val chevronAngle by animateFloatAsState(if (expanded) 0f else 180f, effect(), label = "advancedChevron")
    val sideLabel = when (cmd.executionSide) {
        "app" -> "应用"
        "system" -> "系统"
        else -> "自动"
    }
    val matchLabel = if (cmd.triggerMatch.mode == com.flowglass.engine.MatchMode.ALL) "全部满足" else "任一满足"
    val runModeLabel = when (cmd.runMode) {
        com.flowglass.engine.RunMode.DROP -> "丢弃"
        com.flowglass.engine.RunMode.QUEUE -> "排队"
        com.flowglass.engine.RunMode.RESTART -> "重启"
        com.flowglass.engine.RunMode.PARALLEL -> "并行"
    }
    val collapsedSummary = "$sideLabel · $matchLabel · $runModeLabel"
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
                    AdvancedRowDivider()
                    ExecutionSideControls(state, cmd)
                    AdvancedRowDivider()
                    TriggerPolicyControls(state, cmd)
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
                    ExecutionSideControls(state, cmd)
                    TriggerPolicyControls(state, cmd)
                }
            }
        }
    }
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
                    Type.BodySm, color = C.OnSurfaceVar, lineHeight = 20.sp,
                )
                T(
                    "这些动作无法在系统进程运行，规则会整条回退到应用侧；应用被划掉时按键不会触发。",
                    Type.Caption, color = C.Bad, lineHeight = 18.sp,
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
private fun ConditionPolicyControls(state: AppState, cmd: Cmd) {
    val modes = listOf(
        com.flowglass.engine.MatchMode.ALL,
        com.flowglass.engine.MatchMode.ANY,
        com.flowglass.engine.MatchMode.NONE,
    )
    val selected = modes.indexOf(cmd.conditionMatch.mode).coerceAtLeast(0)
    val hint = when (cmd.conditionMatch.mode) {
        com.flowglass.engine.MatchMode.ANY -> "任一条件满足就会执行"
        com.flowglass.engine.MatchMode.NONE -> "所有条件都不满足才会执行"
        com.flowglass.engine.MatchMode.ALL -> "多个条件全部满足才会执行"
        com.flowglass.engine.MatchMode.CUSTOM -> "当前使用未支持的自定义组合，请重新选择"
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
    val all = cmd.triggerMatch.mode == com.flowglass.engine.MatchMode.ALL
    val windows = listOf(30, 60, 300)
    val windowIndex = windows.indexOf(cmd.triggerMatch.windowSeconds).coerceAtLeast(0)
    val matchSummary = if (all) {
        "状态按当前判断，事件需在窗口内发生"
    } else {
        "任一触发器命中即可执行"
    }
    val runModeSummary = when (cmd.runMode) {
        com.flowglass.engine.RunMode.DROP -> "正在执行时忽略新的触发"
        com.flowglass.engine.RunMode.QUEUE ->
            "最多排队 ${com.flowglass.engine.trigger.MAX_QUEUED_RUNS} 次，结束后依次执行"
        com.flowglass.engine.RunMode.RESTART -> "停止当前运行并重新开始"
        com.flowglass.engine.RunMode.PARALLEL ->
            "最多同时运行 ${com.flowglass.engine.trigger.MAX_PARALLEL_RUNS} 个实例，超出后丢弃"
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
                DropdownItem(text = "排队", summary = "结束后依次执行，最多 ${com.flowglass.engine.trigger.MAX_QUEUED_RUNS} 次"),
                DropdownItem(text = "重启", summary = "停止当前运行并重新开始"),
                DropdownItem(text = "并行", summary = "最多同时运行 ${com.flowglass.engine.trigger.MAX_PARALLEL_RUNS} 个实例"),
            )
        }
        WindowSpinnerPreference(
            items = matchItems,
            selectedIndex = if (all) 1 else 0,
            title = "触发器匹配",
            summary = matchSummary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            onSelectedIndexChange = { index ->
                state.setTriggerMatch(
                    cmd.id,
                    if (index == 1) com.flowglass.engine.MatchMode.ALL else com.flowglass.engine.MatchMode.ANY,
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
        WindowSpinnerPreference(
            items = runModeItems,
            selectedIndex = cmd.runMode.ordinal,
            title = "重复触发策略",
            summary = runModeSummary,
            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            onSelectedIndexChange = { index -> state.setRunMode(cmd.id, com.flowglass.engine.RunMode.entries[index]) },
        )
        return
    }

    T("触发器匹配", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
    PolicySegmented(listOf("任一满足", "全部满足"), if (all) 1 else 0) { index ->
        state.setTriggerMatch(
            cmd.id,
            if (index == 1) com.flowglass.engine.MatchMode.ALL else com.flowglass.engine.MatchMode.ANY,
        )
    }
    if (all) {
        T("事件触发器的有效窗口", Type.Caption, color = C.Muted)
        PolicySegmented(listOf("30 秒", "60 秒", "5 分钟"), windowIndex) {
            state.setTriggerWindow(cmd.id, windows[it])
        }
    }
    T("重复触发策略", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar)
    PolicySegmented(
        com.flowglass.engine.RunMode.entries.map { mode ->
            when (mode) {
                com.flowglass.engine.RunMode.DROP -> "丢弃"
                com.flowglass.engine.RunMode.QUEUE -> "排队"
                com.flowglass.engine.RunMode.RESTART -> "重启"
                com.flowglass.engine.RunMode.PARALLEL -> "并行"
            }
        },
        cmd.runMode.ordinal,
    ) { state.setRunMode(cmd.id, com.flowglass.engine.RunMode.entries[it]) }
    T(matchSummary, Type.Caption, color = C.Muted)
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
