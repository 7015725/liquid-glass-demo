package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolCodec
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.RuleComponent
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/**
 * Secondary editor page for one button inside `action.show_floating_tool`:
 * - Button label (with rule context variable insertion), icon, and tone;
 * - Separate Tap (`单击任务`) and Long-press (`长按任务`) action lists with full
 *   `ActionParameterEditor` parameter editing and parent rule variable inheritance.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingToolButtonEditorPage(
    button: FloatingToolButton,
    buttonNumber: Int,
    cmd: Cmd,
    targets: List<String>,
    variables: List<VariableOption>,
    onAuthorization: (Int) -> Unit,
    onUpdate: (FloatingToolButton) -> Unit,
    onBack: () -> Unit,
) {
    var activeTab by remember(button.id) { mutableIntStateOf(0) } // 0 = tap, 1 = longPress
    var showIconPicker by remember { mutableStateOf(false) }
    var showActionPicker by remember { mutableStateOf(false) }
    var editingActionIndex by remember { mutableStateOf<Int?>(null) }
    val tapIds = remember(button.id) { ActionRowIds(button.tapActions.size) }
    val longPressIds = remember(button.id) { ActionRowIds(button.longPressActions.size) }
    val currentIds = if (activeTab == 0) tapIds else longPressIds

    val currentActions = if (activeTab == 0) button.tapActions else button.longPressActions
    fun updateCurrentActions(next: List<RuleComponent>) {
        if (activeTab == 0) {
            onUpdate(button.copy(tapActions = next))
        } else {
            onUpdate(button.copy(longPressActions = next))
        }
    }

    val editingIndex = editingActionIndex
    if (editingIndex != null && editingIndex in currentActions.indices) {
        val editingComp = currentActions[editingIndex]
        FloatingToolSubActionEditorPage(
            component = editingComp,
            commandTitle = "${cmd.title} · ${button.label.ifBlank { "按钮 $buttonNumber" }}",
            targets = targets,
            variables = variables,
            onAuthorization = onAuthorization,
            onSave = { updated ->
                val list = currentActions.toMutableList()
                list[editingIndex] = updated
                updateCurrentActions(list)
                editingActionIndex = null
            },
            onBack = { editingActionIndex = null },
        )
        return
    }

    BackHandler(enabled = true) { onBack() }

    val listScroll = rememberScrollState()
    val autoScroll = rememberEditorAutoScroll(listScroll)
    val fallbackIc = runCatching { Ic.valueOf(button.fallbackIc) }.getOrDefault(Ic.Bolt)
    val toneOptions = listOf(
        "default" to "默认",
        "primary" to "主色",
        "good" to "成功",
        "warn" to "提醒",
        "bad" to "警示",
    )

    Column(
        Modifier
            .fillMaxSize()
            .background(C.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(listScroll)
            .padding(16.dp)
            .testTag("floating-tool-button-editor"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DetailTopBar(
            onBack = onBack,
            title = { T("配置按钮 #$buttonNumber", Type.Title, FontWeight.Bold, maxLines = 1) },
            subtitle = "单击与长按可执行不同任务，支持上下文变量",
            trailing = { TopBarTextButton("完成", onClick = onBack) },
        )

        // Button name + context variable chips
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            T("按钮名称", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Field)
                    .border(1.dp, C.Divider, RoundedRectangle(Corners.Md))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                BasicTextField(
                    value = button.label,
                    onValueChange = { onUpdate(button.copy(label = it.take(FloatingToolButton.MAX_LABEL_LENGTH))) },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = C.OnSurface,
                        fontSize = Type.Field,
                        lineHeight = LineHeight.Field,
                    ),
                    cursorBrush = SolidColor(C.Primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("floating-tool-btn-label-input"),
                )
            }
            if (variables.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    variables.take(8).forEach { v ->
                        Box(
                            Modifier
                                .clip(Capsule())
                                .background(C.Tonal)
                                .clickable {
                                    val token = "{${v.name}}"
                                    onUpdate(
                                        button.copy(
                                            label = (button.label + token).take(FloatingToolButton.MAX_LABEL_LENGTH),
                                        ),
                                    )
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            T("{${v.name}}", Type.Caption, color = C.OnSurfaceVar, maxLines = 1)
                        }
                    }
                }
            }

            // Icon selector row
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Tonal)
                    .clickable { showIconPicker = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(C.PrimarySoft),
                    contentAlignment = Alignment.Center,
                ) {
                    CommandGlyph(
                        iconId = button.iconId,
                        fallback = fallbackIc,
                        color = C.Primary,
                        size = 18.dp,
                    )
                }
                Column(Modifier.weight(1f)) {
                    T("按钮图标", Type.BodySm, FontWeight.Medium)
                    T(
                        if (button.iconId != null) "已选图标库图标" else "默认内建图标（点击更换）",
                        Type.Caption,
                        color = C.OnSurfaceVar,
                    )
                }
                T("更换", Type.Caption, FontWeight.Medium, C.Primary)
            }

            // Button tone chips
            T("按钮色调", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                toneOptions.forEach { (key, label) ->
                    val selected = button.tone == key
                    Box(
                        Modifier
                            .clip(Capsule())
                            .background(if (selected) C.Primary else C.Tonal)
                            .clickable { onUpdate(button.copy(tone = key)) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        T(
                            label,
                            Type.Caption,
                            if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            if (selected) C.OnPrimary else C.OnSurface,
                        )
                    }
                }
            }
        }

        // Tap / Long-press segmented tabs
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Capsule())
                .background(C.Tonal)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(
                0 to "单击任务（${button.tapActions.size}）",
                1 to "长按任务（${button.longPressActions.size}）",
            ).forEach { (idx, title) ->
                val selected = activeTab == idx
                Box(
                    Modifier
                        .weight(1f)
                        .clip(Capsule())
                        .background(if (selected) C.Card else C.Tonal)
                        .clickable { activeTab = idx }
                        .padding(vertical = 9.dp)
                        .testTag(if (idx == 0) "floating-tool-tab-tap" else "floating-tool-tab-longpress"),
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        title,
                        Type.BodySm,
                        if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        if (selected) C.OnSurface else C.OnSurfaceVar,
                    )
                }
            }
        }

        // Action list for current tab
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (currentActions.isEmpty()) {
                T(
                    if (activeTab == 0) "还没有配置单击任务，点击下方按钮添加。" else "还没有配置长按任务，点击下方按钮添加。",
                    Type.Caption,
                    color = C.Muted,
                )
            } else {
                key(activeTab) {
                    currentIds.sync(currentActions.size)
                    val rows = currentActions.mapIndexed { i, comp -> ActionRow(currentIds.ids()[i], comp) }
                    DragReorderColumn(
                        items = rows,
                        keyOf = { it.id },
                        spacing = 10.dp,
                        stepGap = 10.dp,
                        onDragPointer = autoScroll,
                        onMove = { from, to ->
                            currentIds.reorder(from, to)
                            val next = currentActions.toMutableList()
                            val moved = next.removeAt(from)
                            next.add(to, moved)
                            updateCurrentActions(next)
                        },
                        onItemClick = { row ->
                            editingActionIndex = currentIds.indexOf(row.id).takeIf { it >= 0 }
                        },
                        itemLabel = { index, row ->
                            val name = runCatching {
                                BuiltInComponents.registry().find(row.component.type)?.name
                            }.getOrNull() ?: row.component.type
                            "编辑任务${index + 1} $name"
                        },
                        itemTag = { index, _ -> "floating-tool-subaction-row-$index" },
                    ) { index, row, dragging ->
                        val comp = row.component
                        val meta = BuiltInComponents.registry().find(comp.type)
                        val title = meta?.name ?: comp.type
                        val summary = remember(comp) {
                            if (meta == null) {
                                ""
                            } else {
                                runCatching { ParameterCodec.formatComponent(meta, comp.params) }
                                    .getOrDefault("")
                            }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedRectangle(Corners.Md))
                                .background(C.Tonal)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                T("${index + 1}. $title", Type.BodySm, FontWeight.Medium, maxLines = 1)
                                if (summary.isNotBlank()) {
                                    T(summary, Type.Caption, color = C.OnSurfaceVar, maxLines = 1)
                                }
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (index > 0) {
                                    RowIconButton(Ic.ChevronUp, "上移", enabled = !dragging) {
                                        val next = currentActions.toMutableList()
                                        val item = next.removeAt(index)
                                        next.add(index - 1, item)
                                        currentIds.reorder(index, index - 1)
                                        updateCurrentActions(next)
                                    }
                                }
                                if (index < currentActions.lastIndex) {
                                    RowIconButton(Ic.ChevronUp, "下移", rotateDeg = 180f, enabled = !dragging) {
                                        val next = currentActions.toMutableList()
                                        val item = next.removeAt(index)
                                        next.add(index + 1, item)
                                        currentIds.reorder(index, index + 1)
                                        updateCurrentActions(next)
                                    }
                                }
                                DeleteItemButton(label = "删除", enabled = !dragging) {
                                    val next = currentActions.toMutableList()
                                    next.removeAt(index)
                                    currentIds.removeAt(index)
                                    updateCurrentActions(next)
                                }
                            }
                        }
                    }
                }
            }

            if (currentActions.size < FloatingToolButton.MAX_ACTIONS_PER_TRIGGER) {
                val label = if (activeTab == 0) "添加单击动作" else "添加长按动作"
                EditorAddButton(
                    text = label,
                    label = label,
                    modifier = Modifier.fillMaxWidth().testTag("floating-tool-add-subaction"),
                ) { showActionPicker = true }
            }
        }
    }

    if (showIconPicker) {
        IconPickerDialog(
            title = "选择按钮图标",
            selectedIconId = button.iconId,
            selectedBuiltin = fallbackIc,
            onSelectBuiltin = { ic ->
                onUpdate(button.copy(iconId = null, fallbackIc = ic.name))
            },
            onSelectCatalog = { entry ->
                onUpdate(button.copy(iconId = entry.id))
            },
            onDismiss = { showIconPicker = false },
        )
    }

    if (showActionPicker) {
        FloatingToolActionPickerDialog(
            onSelect = { option ->
                val meta = option.typeId?.let { BuiltInComponents.registry().find(it) }
                if (meta != null) {
                    val defaultParams = meta.params.associate { it.key to it.defaultValue }
                    val newComp = RuleComponent(type = meta.typeId, params = defaultParams)
                    currentIds.add()
                    val next = currentActions + newComp
                    updateCurrentActions(next)
                    showActionPicker = false
                    if (meta.params.isNotEmpty()) {
                        editingActionIndex = next.lastIndex
                    }
                } else {
                    showActionPicker = false
                }
            },
            onDismiss = { showActionPicker = false },
        )
    }
}

private data class ActionRow(val id: Long, val component: RuleComponent)

/** Stable drag keys for an action list whose components have no persisted id. */
private class ActionRowIds(initialCount: Int) {
    private val ids = MutableList(initialCount) { it.toLong() }
    private var nextId = initialCount.toLong()

    fun ids(): List<Long> = ids

    fun sync(count: Int) {
        while (ids.size < count) add()
        while (ids.size > count) ids.removeAt(ids.lastIndex)
    }

    fun add() {
        ids += nextId++
    }

    fun removeAt(index: Int) {
        if (index in ids.indices) ids.removeAt(index)
    }

    fun reorder(from: Int, to: Int) {
        if (from !in ids.indices || to !in ids.indices || from == to) return
        val moved = ids.removeAt(from)
        ids.add(to, moved)
    }

    fun indexOf(id: Long): Int = ids.indexOf(id)
}

@Composable
private fun FloatingToolActionPickerDialog(
    onSelect: (CommandOption) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val allOptions = remember {
        val registry = BuiltInComponents.registry()
        CommandCatalog.options(CommandSection.ACTIONS).filter { opt ->
            val typeId = opt.typeId ?: return@filter false
            if (typeId == FloatingToolCodec.SHOW_TYPE_ID) return@filter false
            val meta = registry.find(typeId) ?: return@filter false
            meta.block?.container != true
        }
    }
    val filtered = remember(allOptions, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            allOptions
        } else {
            allOptions.filter { opt ->
                opt.name.lowercase().contains(q) ||
                    opt.categoryName.lowercase().contains(q) ||
                    opt.searchAliases.lowercase().contains(q) ||
                    opt.detail.lowercase().contains(q)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .heightIn(min = 380.dp, max = 620.dp)
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(16.dp)
                .testTag("floating-tool-action-picker"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetTopBar(title = "添加按钮动作", onClose = onDismiss)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Field)
                    .border(1.dp, C.Divider, RoundedRectangle(Corners.Md))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                    cursorBrush = SolidColor(C.Primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("floating-tool-action-search"),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            T("搜索动作名称或关键词（如 剪贴板、提示、关闭悬浮工具）", Type.Caption, color = C.Muted)
                        }
                        inner()
                    },
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                filtered.forEach { opt ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedRectangle(Corners.Md))
                            .background(C.Tonal)
                            .clickable { onSelect(opt) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineIcon(opt.ic, C.OnSurfaceVar, 20.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T(opt.name, Type.BodySm, FontWeight.Medium, maxLines = 1)
                            if (opt.detail.isNotBlank()) {
                                T(opt.detail, Type.Caption, color = C.OnSurfaceVar, maxLines = 2)
                            }
                        }
                        T(opt.categoryName, Type.Caption, color = C.Muted, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingToolSubActionEditorPage(
    component: RuleComponent,
    commandTitle: String,
    targets: List<String>,
    variables: List<VariableOption>,
    onAuthorization: (Int) -> Unit,
    onSave: (RuleComponent) -> Unit,
    onBack: () -> Unit,
) {
    val meta = remember(component.type) { BuiltInComponents.registry().find(component.type) }
    val initialParam = remember(component, meta) {
        if (meta == null) "" else runCatching { ParameterCodec.formatComponent(meta, component.params) }.getOrDefault("")
    }
    var currentParam by remember(component) { mutableStateOf(initialParam) }
    var invalid by remember { mutableStateOf(false) }
    val draftHolder = remember(component) { MultiParameterDraft() }

    fun commit() {
        if (invalid) return
        val parsed = if (meta == null) {
            component.params
        } else {
            runCatching { ParameterCodec.parseComponent(meta, currentParam) }.getOrElse { return }
        }
        onSave(component.copy(params = parsed))
    }

    BackHandler(enabled = true) { onBack() }

    Column(
        Modifier
            .fillMaxSize()
            .background(C.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("floating-tool-subaction-editor"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DetailTopBar(
            onBack = onBack,
            title = { T(meta?.name ?: component.type, Type.Title, FontWeight.Bold, maxLines = 1) },
            subtitle = "按钮动作参数 · $commandTitle",
            trailing = { TopBarTextButton("完成", onClick = ::commit) },
        )
        val syntheticItem = remember(component, meta, currentParam) {
            CommandItem(
                id = component.id ?: 1L,
                name = meta?.name ?: component.type,
                parameter = currentParam,
                ic = Ic.Bolt,
                typeId = component.type,
            )
        }
        ActionParameterEditor(
            section = CommandSection.ACTIONS,
            item = syntheticItem,
            onParameter = { currentParam = it },
            onDone = ::commit,
            commandTitle = commandTitle,
            onAuthorization = onAuthorization,
            targets = targets,
            variables = variables,
            showDone = false,
            canConfigureOutputs = false,
            onConfigureOutputs = {},
            onValidity = { invalid = it },
            multiParameterDraft = draftHolder,
        )
        Spacer(Modifier.height(12.dp))
    }
}
