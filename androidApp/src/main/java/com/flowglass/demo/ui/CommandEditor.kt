package com.flowglass.demo.ui

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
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
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.exec.ComponentAvailability
import com.flowglass.demo.system.exec.LayerStatus
import com.flowglass.demo.system.exec.componentAvailability
import com.flowglass.demo.system.trigger.listenState
import com.flowglass.engine.ExecutionLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.state.ToggleableState
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import top.yukonga.miuix.kmp.window.WindowDialog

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
    var itemIconMenu by remember { mutableStateOf<ItemIconMenuReq?>(null) }
    var batchSelection by remember { mutableStateOf<ActionBatchSelection?>(null) }
    var highlightedItemId by remember { mutableStateOf<Long?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var quitEditorOpen by remember { mutableStateOf(false) }
    var hooksEditorOpen by remember { mutableStateOf(false) }
    var titleFocused by remember { mutableStateOf(false) }
    val exec = state.executing[cmd.id] ?: 0
    val currentBlock = state.blockPath.lastOrNull()?.let { cmd.actions.findActionNode(it) }
    LaunchedEffect(cmd.id, cmd.actions, state.blockPath) {
        val valid = state.validBlockPath(state.blockPath)
        if (valid != state.blockPath) state.blockPath = valid
    }
    LaunchedEffect(cmd.id, state.blockPath) { panel = null; itemIconMenu = null; batchSelection = null }
    LaunchedEffect(panel, moreOpen) { if (panel != null || moreOpen) itemIconMenu = null }
    LaunchedEffect(highlightedItemId) {
        if (highlightedItemId != null) {
            kotlinx.coroutines.delay(1800)
            highlightedItemId = null
        }
    }
    fun back() {
        if (hooksEditorOpen) hooksEditorOpen = false
        else if (quitEditorOpen) quitEditorOpen = false
        else if (panel != null) panel = null
        else if (batchSelection != null) batchSelection = null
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
    CompositionLocalProvider(
        LocalItemIconMenu provides ItemIconMenuController(
            activeItemId = itemIconMenu?.itemId,
            onOpen = { section, item, rect ->
                moreOpen = false
                itemIconMenu = ItemIconMenuReq(section, item.id, rect)
            },
        ),
        LocalActionBatch provides ActionBatchController(
            selection = batchSelection,
            onToggle = { id ->
                val cur = batchSelection ?: return@ActionBatchController
                val next = if (id in cur.selectedIds) cur.selectedIds - id else cur.selectedIds + id
                batchSelection = cur.copy(selectedIds = next)
            },
        ),
        LocalHighlightedItemId provides highlightedItemId,
    ) {
    Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
    if (currentBlock == null) {
    Column(Modifier.fillMaxSize()
        .then(if (panel != null) Modifier.clearAndSetSemantics { } else Modifier)
        .statusBarsPadding().navigationBarsPadding().imePadding()
        .then(if (AppStyle.current == UiStyle.MIUIX) Modifier.scrollEndHaptic().overScrollVertical() else Modifier)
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
                TopBarIconButton(
                    Ic.More, "更多",
                    modifier = Modifier.trackMenuAnchor(moreAnchor, moreOpen),
                ) { moreOpen = true }
            },
        )
        if (cmd.descriptionEdited && cmd.desc.isNotBlank()) {
            T(cmd.desc, Type.Label, color = C.OnSurfaceVar, maxLines = 2, lineHeight = LineHeight.Label)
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
                                "自动监听",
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
                                !cmd.enabled -> "已关闭 · 开启后当触发器命中且条件满足时自动执行"
                                !state.running -> "总引擎已暂停，恢复后立即生效"
                                else -> "满足下方触发器与条件时自动运行任务"
                            },
                            Type.Caption,
                            color = C.Muted,
                            lineHeight = LineHeight.Tight,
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
                    val sectionItems = cmd.items(section)
                    val total = sectionItems.size
                    val enabledCount = sectionItems.count { it.enabled }
                    if (total > 0) {
                        val countText = if (enabledCount < total) "已启用 $enabledCount/$total" else total.toString()
                        T(countText, Type.Label, color = C.Muted)
                    }
                    if (section == CommandSection.ACTIONS) {
                        val canRun = cmd.actions.isNotEmpty()
                        Spacer(Modifier.width(8.dp))
                        EditorRunButton(
                            exec = exec,
                            modifier = Modifier.testTag("editor-execute"),
                            height = 36.dp,
                            ready = canRun,
                            onClick = {
                                if (canRun) {
                                    state.execute(cmd, scope, if (cmd.auto) "手动测试" else "手动执行")
                                } else {
                                    state.editorNotice = "请先添加至少一个任务后再运行"
                                }
                            },
                            onStop = if (exec == 1) ({ state.stopExecution(cmd.id) }) else null,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    EditorAddButton("添加", "添加${section.label}") { panel = EditorPanel.Add(section) }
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
        AdvancedOptionsCard(
            state = state,
            cmd = cmd,
            staggerIndex = sections.size,
            onOpenQuit = { quitEditorOpen = true },
            onOpenHooks = { hooksEditorOpen = true },
        )
        Spacer(Modifier.height(16.dp))
    }
    } else {
        BlockPage(state, cmd, currentBlock) { panel = it }
    }
    }
    }
    DeleteCommandDialog(
        show = confirmDelete,
        title = cmd.title,
        onCancel = { confirmDelete = false },
        onConfirm = {
            confirmDelete = false
            state.delete(cmd.id)
        },
    )
    val addPanel = panel as? EditorPanel.Add
    if (addPanel != null) {
        ComponentPickerPage(
            title = if (addPanel.insertAfterId != null) "在下方插入${addPanel.section.label}" else "添加${addPanel.section.label}",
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
                            addPanel.insertAfterId,
                        )
                        state.openBlock(id)
                    }
                    // Parameterless components (if, break, toastless actions, ...) are
                    // complete as soon as they are picked.
                    meta == null || meta.params.isEmpty() -> {
                        state.addComponentDirect(
                            cmd.id, addPanel.section, option, addPanel.parentId, addPanel.branch,
                            addPanel.insertAfterId,
                        )
                    }
                    else -> state.startComponentDraft(
                        cmd.id, addPanel.section, option, addPanel.parentId, addPanel.branch,
                        addPanel.insertAfterId,
                    )
                }
            },
        )
    } else {
        panel?.let { active ->
            EditorGlassPanel(backdrop, when (active) {
                is EditorPanel.Add -> "添加${active.section.label}"
                is EditorPanel.Move, is EditorPanel.MoveBatch -> "移动到…"
                EditorPanel.Outline -> "流程大纲"
                is EditorPanel.Note -> "步骤备注"
                EditorPanel.Description -> "编辑描述"
                EditorPanel.Icons -> "选择图标"
                EditorPanel.Variables -> "变量"
            },
                bottom = active is EditorPanel.Move || active is EditorPanel.MoveBatch ||
                    active is EditorPanel.Outline || active is EditorPanel.Note,
                contentScrollable = active != EditorPanel.Icons,
                maxHeightFraction = if (active == EditorPanel.Icons) 0.90f else 0.78f,
                onClose = { panel = null }) {
                when (active) {
                    EditorPanel.Icons -> CommandIconPicker(state, cmd, onPicked = { panel = null })
                    is EditorPanel.Add -> Unit
                    is EditorPanel.Move -> MoveToPanel(state, cmd, active.sourceId) { panel = null }
                    is EditorPanel.MoveBatch -> MoveToPanel(state, cmd, active.sourceIds) { panel = null }
                    EditorPanel.Outline -> FlowOutlinePanel(
                        state = state,
                        cmd = cmd,
                        currentBlockId = currentBlock?.id,
                        onJumpToRoot = {
                            panel = null
                            state.gotoBlock(-1)
                        },
                        onJumpToBlock = { blockId ->
                            panel = null
                            state.openBlockAt(blockId)
                        },
                        onJumpToStep = { parentBlockId, stepId ->
                            panel = null
                            if (parentBlockId == null) state.gotoBlock(-1)
                            else state.openBlockAt(parentBlockId)
                            highlightedItemId = stepId
                        },
                    )
                    is EditorPanel.Note -> ItemNotePanel(state, cmd, active.section, active.itemId) { panel = null }
                    EditorPanel.Description -> DescriptionPanel(state, cmd) { panel = null }
                    EditorPanel.Variables -> VariablePanel(state, cmd)
                }
            }
        }
    }
    if (hooksEditorOpen) {
        Box(
            Modifier.fillMaxSize().zIndex(3f)
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            CommandHooksEditorPage(
                state = state,
                cmd = cmd,
                onAuthorization = onAuthorization,
                onBack = { hooksEditorOpen = false },
            )
        }
    }
    if (quitEditorOpen) {
        Box(
            Modifier.fillMaxSize().zIndex(3f)
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            CommandQuitEditorPage(
                state = state,
                cmd = cmd,
                onAuthorization = onAuthorization,
                onBack = { quitEditorOpen = false },
            )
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
    batchSelection?.let { activeBatch ->
        BatchActionBar(
            state = state,
            cmd = cmd,
            selection = activeBatch,
            modifier = Modifier.align(Alignment.BottomCenter),
            onUpdateSelection = { batchSelection = it },
            onMove = { ids ->
                batchSelection = null
                panel = EditorPanel.MoveBatch(ids)
            },
            onClose = { batchSelection = null },
        )
    }
        // Drawn in the editor root, not a Popup, so it can sample the page behind it as glass.
        OverlayMenu(
            anchor = moreAnchor.value,
            open = moreOpen,
            onDismiss = { moreOpen = false },
            items = buildList {
                if (cmd.actions.isNotEmpty()) {
                    add(MenuItemSpec("流程大纲", Ic.List) { moreOpen = false; panel = EditorPanel.Outline })
                }
                add(MenuItemSpec("编辑描述", Ic.Edit) { moreOpen = false; panel = EditorPanel.Description })
                add(MenuItemSpec("变量", Ic.Variable) { moreOpen = false; panel = EditorPanel.Variables })
                add(MenuItemSpec("换图标", Ic.Image) { moreOpen = false; panel = EditorPanel.Icons })
                add(
                    MenuItemSpec("创建副本", Ic.Copy) {
                        moreOpen = false
                        state.duplicate(cmd.id)?.let { copyId ->
                            state.openEditor(copyId)
                            state.editorNotice = "已创建副本"
                        }
                    },
                )
                add(MenuItemSpec("分享", Ic.Share) { moreOpen = false; shareCommand(context, cmd) })
                add(
                    MenuItemSpec("删除指令", Ic.Trash, danger = true) {
                        moreOpen = false
                        confirmDelete = true
                    },
                )
            },
            backdrop = backdrop,
        )
        val activeIconMenu = itemIconMenu
        val iconMenuItem = activeIconMenu?.let { req ->
            when (req.section) {
                CommandSection.TRIGGERS -> cmd.triggers.firstOrNull { it.id == req.itemId }
                CommandSection.CONDITIONS -> cmd.conditions.firstOrNull { it.id == req.itemId }
                    ?: cmd.actions.findItem(req.itemId)
                CommandSection.ACTIONS -> cmd.actions.findItem(req.itemId)
            }
        }
        ItemQuickMenu(
            anchor = activeIconMenu?.anchor,
            open = activeIconMenu != null && iconMenuItem != null,
            header = iconMenuItem?.let { item ->
                QuickMenuHeader(
                    title = item.name,
                    icon = item.ic,
                    statusLabel = if (item.enabled) "已启用" else "已停用",
                    statusActive = item.enabled,
                )
            },
            actions = if (activeIconMenu != null && iconMenuItem != null) {
                val section = activeIconMenu.section
                val meta = iconMenuItem.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
                val isBlock = meta?.block != null
                val hasOutputs = meta != null &&
                    meta.kind != com.flowglass.engine.ComponentKind.CONDITION &&
                    com.flowglass.engine.OutputCatalog.allOutputs(meta).isNotEmpty()
                val toggleSubtitle = when (section) {
                    CommandSection.TRIGGERS -> if (iconMenuItem.enabled) "暂停此触发器监听" else "恢复此触发器监听"
                    CommandSection.CONDITIONS -> if (iconMenuItem.enabled) "暂时跳过此条件判断" else "恢复此条件判断"
                    CommandSection.ACTIONS -> if (iconMenuItem.enabled) "运行时跳过此步骤" else "运行时恢复执行"
                }
                buildList {
                    if (section == CommandSection.ACTIONS) {
                        add(
                            QuickMenuAction(
                                label = if (exec == 1) "正在运行中…" else "运行此动作",
                                subtitle = if (isBlock) "单独运行此流程块及其内部步骤" else "立即单独执行此步骤",
                                icon = Ic.Play,
                                accent = true,
                                enabled = exec != 1,
                                testTag = "item-menu-run-single",
                            ) {
                                state.executeSingleAction(cmd, iconMenuItem.id, scope)
                            },
                        )
                    }
                    add(
                        if (iconMenuItem.enabled) {
                            QuickMenuAction(
                                label = "停用",
                                subtitle = toggleSubtitle,
                                icon = Ic.Power,
                                testTag = "item-menu-disable",
                            ) {
                                state.setItemEnabled(cmd.id, iconMenuItem.id, false)
                            }
                        } else {
                            QuickMenuAction(
                                label = "启用",
                                subtitle = toggleSubtitle,
                                icon = Ic.Power,
                                accent = true,
                                testTag = "item-menu-enable",
                            ) {
                                state.setItemEnabled(cmd.id, iconMenuItem.id, true)
                            }
                        },
                    )
                    if (section == CommandSection.CONDITIONS) {
                        add(
                            QuickMenuAction(
                                label = if (iconMenuItem.invert) "取消取反" else "条件取反",
                                subtitle = if (iconMenuItem.invert) "恢复为满足时通过" else "改为不满足时通过",
                                icon = Ic.Refresh,
                                accent = iconMenuItem.invert,
                                testTag = "item-menu-invert",
                            ) {
                                state.setItemInverted(cmd.id, iconMenuItem.id, !iconMenuItem.invert)
                            },
                        )
                    }
                    if (section == CommandSection.ACTIONS) {
                        val (currentPolicyLabel, nextPolicy, nextPolicyLabel) = when (iconMenuItem.onError) {
                            com.flowglass.engine.OnError.STOP -> Triple(
                                "失败即停",
                                com.flowglass.engine.OnError.CONTINUE,
                                "忽略继续",
                            )
                            com.flowglass.engine.OnError.CONTINUE -> if (isBlock) {
                                Triple("忽略继续", com.flowglass.engine.OnError.STOP, "失败即停")
                            } else {
                                Triple("忽略继续", com.flowglass.engine.OnError.RETRY, "重试一次")
                            }
                            com.flowglass.engine.OnError.RETRY -> Triple(
                                "重试一次",
                                com.flowglass.engine.OnError.STOP,
                                "失败即停",
                            )
                        }
                        add(
                            QuickMenuAction(
                                label = "失败策略：$currentPolicyLabel",
                                subtitle = "点此切换为「$nextPolicyLabel」",
                                icon = Ic.Shield,
                                accent = iconMenuItem.onError != com.flowglass.engine.OnError.STOP,
                                dismissOnClick = false,
                                testTag = "item-menu-onerror",
                            ) {
                                state.setItemOnError(cmd.id, CommandSection.ACTIONS, iconMenuItem.id, nextPolicy)
                            },
                        )
                        if (isBlock && hasOutputs) {
                            val enabledOutputs = iconMenuItem.outputs.count { it.enabled }
                            add(
                                QuickMenuAction(
                                    label = "输出变量",
                                    subtitle = if (enabledOutputs > 0) "已启用 $enabledOutputs 个输出" else "配置此流程块输出",
                                    icon = Ic.OutputVars,
                                    testTag = "item-menu-outputs",
                                ) {
                                    state.outputItemId = iconMenuItem.id
                                },
                            )
                        }
                    }
                    add(
                        QuickMenuAction(
                            label = if (iconMenuItem.note.isNotBlank()) "编辑备注" else "添加备注",
                            subtitle = iconMenuItem.note.ifBlank { "给步骤加一句说明便于区分" },
                            icon = Ic.Edit,
                            testTag = "item-menu-note",
                        ) {
                            panel = EditorPanel.Note(section, iconMenuItem.id)
                        },
                    )
                    val insertSlot = when (section) {
                        CommandSection.TRIGGERS -> null
                        CommandSection.CONDITIONS -> if (cmd.conditions.any { it.id == iconMenuItem.id }) null
                        else cmd.actions.locateCondition(iconMenuItem.id)
                        CommandSection.ACTIONS -> cmd.actions.locateStep(iconMenuItem.id)
                    }
                    add(
                        QuickMenuAction(
                            label = "在下方插入",
                            subtitle = "在当前位置后直接新增${section.label}",
                            icon = Ic.Plus,
                            dividerBefore = true,
                            testTag = "item-menu-insert-below",
                        ) {
                            panel = EditorPanel.Add(
                                section = section,
                                parentId = insertSlot?.parentId,
                                branch = insertSlot?.branch,
                                insertAfterId = iconMenuItem.id,
                            )
                        },
                    )
                    val duplicateSubtitle = when (section) {
                        CommandSection.TRIGGERS -> "在下方创建相同触发器"
                        CommandSection.CONDITIONS -> "在下方创建相同条件"
                        CommandSection.ACTIONS -> if (isBlock) "连同内部步骤一起复制" else "在下方创建相同步骤"
                    }
                    add(
                        QuickMenuAction(
                            label = "复制到下方",
                            subtitle = duplicateSubtitle,
                            icon = Ic.Copy,
                            testTag = "item-menu-duplicate",
                        ) {
                            state.duplicateItem(cmd.id, section, iconMenuItem.id)
                        },
                    )
                    if (section == CommandSection.ACTIONS) {
                        add(
                            QuickMenuAction(
                                label = "移动到…",
                                subtitle = if (isBlock) "调整位置或移入其他块" else "调整位置或移入流程块",
                                icon = Ic.UpDown,
                                testTag = "item-menu-move",
                            ) {
                                panel = EditorPanel.Move(iconMenuItem.id)
                            },
                        )
                        add(
                            QuickMenuAction(
                                label = "用「如果」包裹",
                                subtitle = "把此步骤放进新建的条件块",
                                icon = Ic.Layers,
                                testTag = "item-menu-wrap-if",
                            ) {
                                state.wrapActionsInBlock(cmd.id, listOf(iconMenuItem.id), "block.if")
                            },
                        )
                        val hostedCount = iconMenuItem.children.size + iconMenuItem.branches.sumOf { it.children.size }
                        if (isBlock && iconMenuItem.canHostSteps() && hostedCount > 0) {
                            add(
                                QuickMenuAction(
                                    label = "解包到外层",
                                    subtitle = "保留内部 $hostedCount 步并移除外层块",
                                    icon = Ic.ArrowUp,
                                    testTag = "item-menu-unwrap",
                                ) {
                                    state.unwrapBlock(cmd.id, iconMenuItem.id)
                                },
                            )
                        }
                        if (insertSlot != null) {
                            add(
                                QuickMenuAction(
                                    label = "多选编排",
                                    subtitle = "批量启停、打包或移动同级步骤",
                                    icon = Ic.Check,
                                    testTag = "item-menu-multiselect",
                                ) {
                                    batchSelection = ActionBatchSelection(
                                        parentId = insertSlot.parentId,
                                        branch = insertSlot.branch,
                                        selectedIds = setOf(iconMenuItem.id),
                                    )
                                },
                            )
                        }
                        val lastStep = state.lastRunSteps[cmd.id]?.get(iconMenuItem.id)
                        if (lastStep?.status == com.flowglass.demo.system.exec.StepStatus.FAILURE &&
                            lastStep.detail.isNotBlank()
                        ) {
                            add(
                                QuickMenuAction(
                                    label = "复制报错信息",
                                    subtitle = lastStep.detail.lineSequence().firstOrNull()?.take(24).orEmpty(),
                                    icon = Ic.Copy,
                                    danger = true,
                                    dividerBefore = true,
                                    testTag = "item-menu-copy-error",
                                ) {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("步骤报错信息", lastStep.detail))
                                    state.editorNotice = "已复制报错信息"
                                },
                            )
                        }
                    }
                }
            } else {
                emptyList()
            },
            onDismiss = { itemIconMenu = null },
            backdrop = backdrop,
        )
    }
}

internal fun AppState.validateOutputName(cmdId: Long, itemId: Long, name: String): String? =
    VariableCatalog.validateName(
        this, name, ownerId = cmdId, scope = com.flowglass.engine.VariableScope.OUTPUT, ignoreItem = itemId,
    )

internal sealed interface EditorPanel {
    data object Icons : EditorPanel
    data class Add(
        val section: CommandSection,
        val parentId: Long? = null,
        val branch: Int? = null,
        val insertAfterId: Long? = null,
    ) : EditorPanel
    data class Move(val sourceId: Long) : EditorPanel
    data class MoveBatch(val sourceIds: List<Long>) : EditorPanel
    data object Outline : EditorPanel
    data class Note(val section: CommandSection, val itemId: Long) : EditorPanel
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
        Ic.Globe -> "地球"; Ic.Signal -> "信号"; Ic.Power -> "开关"
    }

/** Original press spring, with equivalent keyboard/accessibility activation. */
internal fun Modifier.editorAction(label: String, action: () -> Unit): Modifier =
    // pressable provides role, focus, Enter/Space and the click action; the label is merged onto
    // that same semantics node so tests and screen readers find one actionable button.
    pressable(onClick = action).semantics(mergeDescendants = true) { contentDescription = label }

@Composable
internal fun ValidationBanner(state: AppState, cmd: Cmd, issues: List<ValidationIssue>) {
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
                        T(issue.text, Type.Caption, color = C.Bad, lineHeight = LineHeight.Caption, maxLines = 3,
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
    T("只显示你手写的描述；留空则列表不显示说明。", Type.Caption, color = C.Muted, lineHeight = LineHeight.Caption)
    if (AppStyle.current == UiStyle.MIUIX) {
        Box(Modifier.fillMaxWidth()) {
            MiuixTextField(
                state = miuixState,
                modifier = Modifier.fillMaxWidth().testTag("description-editor").imeAutoScroll(),
                singleLine = false,
                minLines = 4,
                maxLines = 5,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm, lineHeight = LineHeight.BodySm),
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
            textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm, lineHeight = LineHeight.BodySm),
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
internal fun DeleteItemButton(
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

private data class ItemIconMenuReq(
    val section: CommandSection,
    val itemId: Long,
    val anchor: androidx.compose.ui.geometry.Rect,
)

private data class ItemIconMenuController(
    val activeItemId: Long?,
    val onOpen: (CommandSection, CommandItem, androidx.compose.ui.geometry.Rect) -> Unit,
)

private val LocalItemIconMenu = compositionLocalOf<ItemIconMenuController?> { null }

private data class ActionBatchSelection(
    val parentId: Long?,
    val branch: Int?,
    val selectedIds: Set<Long>,
)

private data class ActionBatchController(
    val selection: ActionBatchSelection?,
    val onToggle: (Long) -> Unit,
)

private val LocalActionBatch = compositionLocalOf<ActionBatchController?> { null }
private val LocalHighlightedItemId = compositionLocalOf<Long?> { null }

@Composable
private fun BatchSelectIndicator(
    selected: Boolean,
    size: Dp,
    itemId: Long,
    onToggle: () -> Unit,
) {
    Box(
        Modifier.size(size)
            .testTag("batch-check-$itemId")
            .clip(Capsule())
            .then(
                if (selected) Modifier.background(C.Primary)
                else Modifier.background(C.Tonal).border(1.5.dp, C.Muted, Capsule()),
            )
            .editorAction(if (selected) "取消选中" else "选中步骤", onToggle),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) LineIcon(Ic.Check, C.OnPrimary, 16.dp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchActionBar(
    state: AppState,
    cmd: Cmd,
    selection: ActionBatchSelection,
    modifier: Modifier = Modifier,
    onUpdateSelection: (ActionBatchSelection) -> Unit,
    onMove: (List<Long>) -> Unit,
    onClose: () -> Unit,
) {
    val siblings = cmd.actions.actionChildrenOf(selection.parentId, selection.branch).orEmpty()
    val orderedIds = siblings.filter { it.id in selection.selectedIds }.map { it.id }
    val selectedItems = siblings.filter { it.id in selection.selectedIds }
    val allSelected = siblings.isNotEmpty() && orderedIds.size == siblings.size
    val allEnabled = selectedItems.isNotEmpty() && selectedItems.all { it.enabled }
    val shape = RoundedRectangle(Corners.Card)
    Column(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("batch-action-bar")
            .clip(shape)
            .background(C.Card)
            .border(1.dp, C.Divider, shape)
            .pointerInput(Unit) { detectTapGestures { } }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            T(
                "已选 ${orderedIds.size} 项",
                Type.Body,
                FontWeight.SemiBold,
                C.OnSurface,
                modifier = Modifier.weight(1f),
            )
            EditorPill(
                if (allSelected) "取消全选" else "全选",
                if (allSelected) "取消全选当前列表" else "全选当前列表",
                Modifier.testTag("batch-select-all"),
            ) {
                val next = if (allSelected) emptySet() else siblings.map { it.id }.toSet()
                onUpdateSelection(selection.copy(selectedIds = next))
            }
            Spacer(Modifier.width(8.dp))
            EditorPill("退出", "退出多选模式", Modifier.testTag("batch-cancel"), action = onClose)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val hasSelection = orderedIds.isNotEmpty()
            EditorPill(
                if (allEnabled) "批量停用" else "批量启用",
                if (allEnabled) "停用所选步骤" else "启用所选步骤",
                Modifier.testTag("batch-toggle-enabled").alpha(if (hasSelection) 1f else 0.45f),
            ) {
                if (hasSelection) {
                    state.setActionsEnabled(cmd.id, orderedIds, !allEnabled)
                    onClose()
                }
            }
            EditorPill(
                "包进如果",
                "把所选步骤包裹进如果块",
                Modifier.testTag("batch-wrap-if").alpha(if (hasSelection) 1f else 0.45f),
            ) {
                if (hasSelection) {
                    state.wrapActionsInBlock(cmd.id, orderedIds, "block.if")
                    onClose()
                }
            }
            EditorPill(
                "包进循环",
                "把所选步骤包裹进循环块",
                Modifier.testTag("batch-wrap-loop").alpha(if (hasSelection) 1f else 0.45f),
            ) {
                if (hasSelection) {
                    state.wrapActionsInBlock(cmd.id, orderedIds, "block.loop")
                    onClose()
                }
            }
            EditorPill(
                "移动到…",
                "把所选步骤移动到其他位置",
                Modifier.testTag("batch-move").alpha(if (hasSelection) 1f else 0.45f),
            ) {
                if (hasSelection) onMove(orderedIds)
            }
            Box(
                Modifier.testTag("batch-delete")
                    .alpha(if (hasSelection) 1f else 0.45f)
                    .clip(Capsule())
                    .background(C.BadSoft)
                    .editorAction("删除所选步骤") {
                        if (hasSelection) {
                            state.removeActionsWithUndo(cmd.id, orderedIds)
                            onClose()
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                T("删除", Type.Label, FontWeight.SemiBold, C.Bad, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ItemNotePanel(
    state: AppState,
    cmd: Cmd,
    section: CommandSection,
    itemId: Long,
    onDone: () -> Unit,
) {
    val item = when (section) {
        CommandSection.TRIGGERS -> cmd.triggers.firstOrNull { it.id == itemId }
        CommandSection.CONDITIONS -> cmd.conditions.firstOrNull { it.id == itemId }
            ?: cmd.actions.findItem(itemId)
        CommandSection.ACTIONS -> cmd.actions.findItem(itemId)
    } ?: return
    var text by remember(item.id) { mutableStateOf(item.note) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        T("为「${item.name}」添加备注", Type.BodySm, FontWeight.SemiBold, C.OnSurface)
        T("备注会显示在步骤列表与流程大纲中，方便长流程快速辨识。", Type.Caption, color = C.Muted)
        if (AppStyle.current == UiStyle.MIUIX) {
            MiuixTextField(
                value = text,
                onValueChange = { text = it.take(80) },
                modifier = Modifier.fillMaxWidth().testTag("item-note-field").imeAutoScroll(),
                placeholder = "例如：判断夜间充电状态、解析返回 JSON…",
                singleLine = true,
            )
        } else {
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Tonal)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (text.isEmpty()) T("例如：判断夜间充电状态、解析返回 JSON…", Type.Body, color = C.Muted, maxLines = 1)
                BasicTextField(
                    value = text,
                    onValueChange = { text = it.take(80) },
                    modifier = Modifier.fillMaxWidth().testTag("item-note-field").imeAutoScroll(),
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                    singleLine = true,
                    cursorBrush = SolidColor(C.Primary),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (item.note.isNotBlank() || text.isNotBlank()) {
                EditorPill("清空", "清空备注", Modifier.testTag("item-note-clear")) {
                    state.setItemNote(cmd.id, section, item.id, "")
                    onDone()
                }
            }
            Box(
                Modifier.testTag("item-note-save")
                    .clip(Capsule())
                    .background(C.Primary)
                    .editorAction("保存备注") {
                        state.setItemNote(cmd.id, section, item.id, text)
                        onDone()
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                T("保存", Type.Label, FontWeight.SemiBold, C.OnPrimary, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun ItemIconTrigger(
    section: CommandSection,
    item: CommandItem,
    size: Dp = 34.dp,
    onTonal: Boolean = false,
    interactive: Boolean = true,
    badge: Boolean = true,
) {
    val controller = LocalItemIconMenu.current
    val coords = remember(item.id) { arrayOfNulls<LayoutCoordinates>(1) }
    val clickable = interactive && controller != null
    val active = controller?.activeItemId == item.id
    Box(
        Modifier
            .size(size)
            .testTag("item-icon-${item.id}")
            .onGloballyPositioned { coords[0] = it }
            .clip(Capsule())
            .then(
                when {
                    active -> Modifier.background(C.PrimarySoft).border(1.5.dp, C.Primary, Capsule())
                    badge -> Modifier.background(if (onTonal) C.Card else C.Tonal)
                    else -> Modifier
                },
            )
            .then(
                if (clickable) {
                    Modifier.editorAction("${item.name}快捷操作") {
                        val rect = coords[0]?.takeIf { it.isAttached }?.boundsInWindow()
                            ?: androidx.compose.ui.geometry.Rect.Zero
                        controller.onOpen(section, item, rect)
                    }
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            )
            .alpha(if (item.enabled || active) 1f else 0.55f),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(item.ic, if (item.enabled || active) C.OnSurfaceVar else C.Muted, if (size < 32.dp) 16.dp else 20.dp)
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
            ItemIconTrigger(section = section, item = item, interactive = !dragging)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).testTag("item-text-${item.id}")) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val titleText = buildString {
                        if (section == CommandSection.CONDITIONS && item.invert) append("非 · ")
                        append(item.name)
                    }
                    T(
                        titleText,
                        Type.Body,
                        FontWeight.SemiBold,
                        color = if (item.enabled) C.OnSurface else C.Muted,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!item.enabled) {
                        DisabledActionBadge(onTonal = false)
                    }
                }
                if (item.note.isNotBlank()) {
                    T(item.note, Type.Caption, FontWeight.Medium, C.Primary, maxLines = 1)
                }
                T(
                    itemParameterLabel(section, item),
                    Type.Label,
                    color = if (item.enabled) C.OnSurfaceVar else C.Muted,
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
        T(text, Type.Caption, color = color, lineHeight = LineHeight.Caption, modifier = Modifier.weight(1f))
        if (onDismiss != null) EditorIconButton(Ic.Close, "关闭提示") { onDismiss() }
    }
}

/** The "..." menu on every step: order changes plus in/out of the enclosing block. */
@Composable
private fun EditorRunButton(
    exec: Int,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    ready: Boolean = true,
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
            !ready -> C.Tonal
            else -> C.Primary
        }, effect(), label = "headerRunBg",
    )
    val fg = when {
        exec == 2 -> C.GoodText
        !ready && exec == 0 -> C.Muted
        else -> C.OnPrimary
    }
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
internal fun DeleteCommandDialog(
    show: Boolean,
    title: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        WindowDialog(
            show = show,
            title = "删除指令？",
            summary = "「$title」删除后可在提示条撤销。",
            onDismissRequest = onCancel,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = "取消删除" },
                )
                TextButton(
                    text = "删除",
                    onClick = onConfirm,
                    colors = ButtonDefaults.textButtonColors(
                        color = C.Bad,
                        textColor = C.OnBad,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = "确认删除" },
                )
            }
        }
        return
    }
    if (!show) return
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
                T("「$title」删除后可在提示条撤销。", Type.BodySm, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm)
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
private fun DisabledActionBadge(onTonal: Boolean = false) {
    Box(
        Modifier.clip(Capsule()).background(if (onTonal) C.Card else C.Tonal)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        T("已停用", Type.Caption, FontWeight.Medium, C.Muted, maxLines = 1)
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
internal fun BlockAddButton(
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
internal fun ActionList(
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
                                while (true) {
                                    val order = preview ?: items.map { it.id }
                                    val pos = order.indexOf(item.id)
                                    if (pos < 0) break
                                    val downNeighbor = order.getOrNull(pos + 1)
                                    val downStep = downNeighbor?.let { (heights[it]?.toFloat() ?: 72f) + gap }
                                    val upNeighbor = order.getOrNull(pos - 1)
                                    val upStep = upNeighbor?.let { (heights[it]?.toFloat() ?: 72f) + gap }
                                    when {
                                        downStep != null && dragY > downStep / 2f -> {
                                            movePreview(item.id, 1)
                                            dragY -= downStep
                                        }
                                        upStep != null && dragY < -upStep / 2f -> {
                                            movePreview(item.id, -1)
                                            dragY += upStep
                                        }
                                        else -> break
                                    }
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
    dragging: Boolean = false,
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
    val batch = LocalActionBatch.current
    val inBatch = batch?.selection != null && batch.selection.parentId == parentId && batch.selection.branch == branch
    val batchSelected = inBatch && item.id in batch.selection.selectedIds
    val highlighted = LocalHighlightedItemId.current == item.id
    val batchState = rememberUpdatedState(batch)
    val inBatchState = rememberUpdatedState(inBatch)
    val rowPadding = if (compact) 10.dp else 14.dp
    val cardShape = RoundedRectangle(Corners.Card)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().onGloballyPositioned { onMeasuredHeight(it.size.height) }
                .testTag("block-card-${item.id}")
                .clip(cardShape)
                .background(if (batchSelected) C.PrimarySoft else C.Tonal)
                .then(if (batchSelected || highlighted) Modifier.border(1.5.dp, C.Primary, cardShape) else Modifier)
                .padding(rowPadding)
                .pointerInput(item.id) {
                    detectTapGestures(onTap = {
                        if (inBatchState.value) batchState.value?.onToggle?.invoke(item.id)
                        else onOpenBlock(item.id)
                    })
                }
                .pointerInput(item.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { if (!inBatchState.value) dragStart.value() },
                        onDragEnd = { if (!inBatchState.value) dragEnd.value() },
                        onDragCancel = { if (!inBatchState.value) dragCancel.value() },
                        onDrag = { change, amount ->
                            if (!inBatchState.value) {
                                change.consume()
                                dragMove.value(amount.y)
                            }
                        },
                    )
                }
                .semantics {
                    contentDescription = if (inBatch) "选择${item.name}块" else "打开${item.name}块"
                    onClick(label = if (inBatch) "切换选中" else "打开块") {
                        if (inBatch) batch.onToggle(item.id) else onOpenBlock(item.id)
                        true
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (inBatch) {
                BatchSelectIndicator(
                    selected = batchSelected,
                    size = if (compact) 32.dp else 36.dp,
                    itemId = item.id,
                    onToggle = { batch.onToggle(item.id) },
                )
            } else {
                ItemIconTrigger(
                    section = CommandSection.ACTIONS,
                    item = item,
                    size = if (compact) 32.dp else 36.dp,
                    onTonal = true,
                    interactive = !dragging,
                )
            }
            Spacer(Modifier.width(if (compact) 8.dp else 10.dp))
            Column(Modifier.weight(1f).testTag("action-text-${item.id}"), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    T(
                        item.name,
                        Type.CardTitle,
                        FontWeight.SemiBold,
                        color = if (item.enabled) C.OnSurface else C.Muted,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!item.enabled) {
                        DisabledActionBadge(onTonal = true)
                    } else {
                        T("块", Type.Caption, FontWeight.SemiBold, C.Muted, maxLines = 1)
                    }
                    if (item.onError != com.flowglass.engine.OnError.STOP) {
                        val errLabel = when (item.onError) {
                            com.flowglass.engine.OnError.CONTINUE -> "忽略错误"
                            com.flowglass.engine.OnError.RETRY -> "重试1次"
                            com.flowglass.engine.OnError.STOP -> ""
                        }
                        Box(
                            Modifier.clip(Capsule()).background(C.Card)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            T(errLabel, Type.Caption, color = C.Muted, maxLines = 1)
                        }
                    }
                }
                if (item.note.isNotBlank()) {
                    T(item.note, Type.Caption, FontWeight.Medium, C.Primary, maxLines = 1)
                }
                T(summary, Type.Label, color = if (item.enabled) C.OnSurfaceVar else C.Muted, maxLines = 2)
                T(preview, Type.Caption, color = C.Muted, maxLines = 1)
                if (issueCount > 0) T("块内有 $issueCount 个问题", Type.Caption, color = C.Bad, maxLines = 1)
            }
            if (!inBatch) {
                Spacer(Modifier.width(4.dp))
                LineIcon(Ic.ChevronRight, C.Muted, 18.dp)
                Spacer(Modifier.width(2.dp))
                ActionDeleteButton(state, cmd, item, compact, enabled = !dragging)
            }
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
            parentId = parentId, branch = branch, compact = compact, dragging = dragging,
            onMeasuredHeight = onMeasuredHeight, onDragStart = onDragStart,
            onDrag = onDrag, onDragEnd = onDragEnd, onDragCancel = onDragCancel,
            onPanel = onPanel, onOpenBlock = onOpenBlock,
        )
        return
    }
    val batch = LocalActionBatch.current
    val inBatch = batch?.selection != null && batch.selection.parentId == parentId && batch.selection.branch == branch
    val batchSelected = inBatch && item.id in batch.selection.selectedIds
    val highlighted = LocalHighlightedItemId.current == item.id
    val batchState = rememberUpdatedState(batch)
    val inBatchState = rememberUpdatedState(inBatch)
    val rowShape = RoundedRectangle(Corners.Md)
    Column(Modifier.fillMaxWidth().onGloballyPositioned {
            topInRoot = it.positionInRoot().y
            onMeasuredHeight(it.size.height)
        },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .testTag("action-item-${item.id}")
                .then(
                    when {
                        batchSelected -> Modifier.clip(rowShape).background(C.PrimarySoft).border(1.5.dp, C.Primary, rowShape)
                        highlighted -> Modifier.clip(rowShape).border(1.5.dp, C.Primary, rowShape)
                        flat -> Modifier
                        else -> Modifier.clip(rowShape).background(C.Tonal)
                    },
                )
                .padding(if (flat) 12.dp else rowPadding)
                // Tap opens the parameter page; the drag detector only starts after a 300 ms
                // hold, and a scroll gesture cancels the tap because the list consumes it.
                .pointerInput(item.id) {
                    detectTapGestures(onTap = {
                        if (inBatchState.value) batchState.value?.onToggle?.invoke(item.id)
                        else state.openComponentEditor(cmd.id, CommandSection.ACTIONS, item, parentId, branch)
                    })
                }
                .pointerInput(item.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { if (!inBatchState.value) dragStart.value() },
                        onDragEnd = { if (!inBatchState.value) dragEnd.value() },
                        onDragCancel = { if (!inBatchState.value) dragCancel.value() },
                        onDrag = { change, amount ->
                            if (!inBatchState.value) {
                                change.consume()
                                dragMove.value(amount.y)
                                dragPointer.value(topInRoot + change.position.y)
                            }
                        },
                    )
                }
                .semantics {
                    contentDescription = if (inBatch) "选择${item.name}" else "编辑${item.name}"
                    onClick(label = if (inBatch) "切换选中" else "编辑") {
                        if (inBatch) batch.onToggle(item.id)
                        else state.openComponentEditor(cmd.id, CommandSection.ACTIONS, item, parentId, branch)
                        true
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!inBatch && container && nested > 0) {
                Box(Modifier.size(if (compact) 32.dp else 40.dp).clip(Capsule()).background(C.Card)
                    .editorAction(if (open) "折叠${item.name}" else "展开${item.name}") {
                        state.toggleCollapsed(cmd.id, item.id)
                    }, contentAlignment = Alignment.Center) {
                    LineIcon(Ic.ChevronRight, C.OnSurface, if (compact) 18.dp else 20.dp,
                        modifier = Modifier.rotate(if (open) 90f else 0f))
                }
                Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
            }
            if (inBatch) {
                BatchSelectIndicator(
                    selected = batchSelected,
                    size = if (flat) 34.dp else 30.dp,
                    itemId = item.id,
                    onToggle = { batch.onToggle(item.id) },
                )
            } else {
                ItemIconTrigger(
                    section = CommandSection.ACTIONS,
                    item = item,
                    size = if (flat) 34.dp else 30.dp,
                    onTonal = !flat,
                    interactive = !dragging,
                    badge = flat,
                )
            }
            Spacer(Modifier.width(if (compact) 6.dp else 10.dp))
            Column(
                Modifier.weight(1f).then(if (compact) Modifier else Modifier.widthIn(min = 120.dp))
                    .testTag("action-text-${item.id}"),
            ) {
                if (depth >= MaxIndentLevels) T("第 ${depth + 1} 级", Type.Caption, color = C.Muted, maxLines = 1)
                val lastStep = state.lastRunSteps[cmd.id]?.get(item.id)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    T(
                        item.name,
                        Type.Body,
                        FontWeight.SemiBold,
                        color = if (item.enabled) C.OnSurface else C.Muted,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!item.enabled) {
                        DisabledActionBadge(onTonal = !flat)
                    }
                    if (item.onError != com.flowglass.engine.OnError.STOP) {
                        val errLabel = when (item.onError) {
                            com.flowglass.engine.OnError.CONTINUE -> "忽略错误"
                            com.flowglass.engine.OnError.RETRY -> "重试1次"
                            com.flowglass.engine.OnError.STOP -> ""
                        }
                        Box(
                            Modifier.clip(Capsule()).background(if (flat) C.Tonal else C.Card)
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
                if (item.note.isNotBlank()) {
                    T(item.note, Type.Caption, FontWeight.Medium, C.Primary, maxLines = 1)
                }
                val summary = ActionSummary.summarize(item, nested, open)
                T(summary, Type.Label, color = if (item.enabled) C.OnSurfaceVar else C.Muted, maxLines = 2)
                if (lastStep?.status == com.flowglass.demo.system.exec.StepStatus.FAILURE && lastStep.detail.isNotBlank()) {
                    T(lastStep.detail, Type.Caption, color = C.Bad, maxLines = 2)
                }
                hint?.let { T(it, Type.Caption, color = C.Bad, maxLines = 1) }
            }
            if (!inBatch) {
                Spacer(Modifier.width(if (compact) 2.dp else 4.dp))
                if (hasOutputs) {
                    ActionOutputButton(state, item, compact, enabled = !dragging)
                    Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
                }
                ActionDeleteButton(state, cmd, item, compact, enabled = !dragging)
            }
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
