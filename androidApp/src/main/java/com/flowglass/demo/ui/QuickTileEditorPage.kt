package com.flowglass.demo.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.quicktile.QuickTileCoordinator
import com.flowglass.demo.system.quicktile.QuickTileInstaller
import com.flowglass.demo.system.quicktile.QuickTileSlotConfig
import com.flowglass.demo.system.quicktile.QuickTileStore
import com.flowglass.demo.system.quicktile.QuickTileVisualResolver
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/**
 * Full per-slot editor (`SettingsPage.QuickTileEditor`) unified across Miuix and Liquid Glass.
 *
 * Includes live inactive/active dual preview, bordered auto-saving inputs with clear buttons,
 * IconPickerDialog integration, searchable command picker, global variable picker with live values,
 * optional click-to-toggle boolean variable switch, Android 13+ native add prompt, and reset guard.
 */
@Composable
internal fun QuickTileEditorPage(state: AppState) {
    val ctx = LocalContext.current
    val slot = state.activeQuickTileSlot.coerceIn(
        QuickTileSlotConfig.MIN_SLOT,
        QuickTileSlotConfig.MAX_SLOT,
    )
    val storeRev by QuickTileStore.revision.collectAsState()
    val config = remember(slot, storeRev) { QuickTileStore.read(ctx, slot) }

    var showCommandPicker by remember { mutableStateOf(false) }
    var showVariablePicker by remember { mutableStateOf(false) }
    var showIconPicker by remember { mutableStateOf(false) }
    var showManualGuide by remember { mutableStateOf(false) }
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    val allCommands = remember(state.oneTaps.toList(), state.autoCmds.toList()) {
        state.oneTaps + state.autoCmds
    }
    val commandsById = remember(allCommands) { allCommands.associateBy { it.id } }
    val globals = state.engineGlobals
    val resolved = remember(config, commandsById, globals) {
        QuickTileVisualResolver.resolve(config, commandsById, globals)
    }

    fun persist(next: QuickTileSlotConfig) {
        QuickTileCoordinator.saveSlot(ctx, next)
    }

    val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
    val toggleBackdrop = LocalGlassBackdrop.current ?: rememberLayerBackdrop()
    var k = 0

    // Live side-by-side dual preview (Inactive vs Active)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = inset, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                T("未激活效果", Type.Caption, color = C.OnSurfaceVar)
                QuickTileVisualPill(
                    slot = slot,
                    title = resolved.title,
                    subtitle = resolved.subtitle,
                    iconId = resolved.iconId,
                    fallbackIc = resolved.fallbackIc,
                    active = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                T("高亮激活效果", Type.Caption, color = C.OnSurfaceVar)
                QuickTileVisualPill(
                    slot = slot,
                    title = resolved.title,
                    subtitle = resolved.subtitle,
                    iconId = resolved.iconId,
                    fallbackIc = resolved.fallbackIc,
                    active = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        val liveHint = when {
            !config.enabled -> "该槽位目前未启用，启用后即可添加到系统控制中心。"
            config.stateVar.isBlank() -> "当前未绑定高亮变量，控制中心磁贴保持未激活态；所有改动自动保存。"
            resolved.missingStateVar -> "绑定的全局变量「${config.stateVar}」已被删除，请重新选择。"
            resolved.active -> "当前变量「${config.stateVar}」= ${resolved.stateVarCurrentValue}，磁贴处于高亮态。"
            else -> "当前变量「${config.stateVar}」= ${resolved.stateVarCurrentValue ?: "空"}，磁贴处于未激活态。"
        }
        T(
            liveHint,
            Type.Caption,
            color = if (resolved.missingStateVar) C.Bad else C.OnSurfaceVar,
        )
    }

    GroupTitle("槽位与外观", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Grid,
                "启用此磁贴槽位",
                sub = "关闭后将从系统控制中心编辑列表中隐藏该槽位",
            ) {
                persist(config.copy(enabled = !config.enabled))
            },
            divider = true,
            trailing = {
                LiquidToggle(
                    selected = { config.enabled },
                    onSelect = { on -> persist(config.copy(enabled = on)) },
                    backdrop = toggleBackdrop,
                    label = "启用此磁贴槽位",
                )
            },
        )

        val fallbackLabel = resolved.boundCommand?.title?.take(QuickTileSlotConfig.MAX_LABEL_LENGTH)
            ?: QuickTileSlotConfig.defaultLabel(slot)
        QuickTileBorderedInputRow(
            label = "磁贴名称",
            value = config.label,
            placeholder = "留空显示「$fallbackLabel」",
            maxLength = QuickTileSlotConfig.MAX_LABEL_LENGTH,
            clearContentDesc = "清空磁贴名称",
            onValueChange = { text -> persist(config.copy(label = text)) },
        )

        QuickTileBorderedInputRow(
            label = "磁贴副标题（可选）",
            value = config.subtitle,
            placeholder = "Android 10+ 控制中心第二行小字，可留空",
            maxLength = QuickTileSlotConfig.MAX_SUBTITLE_LENGTH,
            clearContentDesc = "清空磁贴副标题",
            onValueChange = { text -> persist(config.copy(subtitle = text)) },
        )

        val iconStatus = when {
            !config.iconId.isNullOrBlank() || !config.fallbackIc.isNullOrBlank() -> "已自定义图标"
            !resolved.boundCommand?.iconId.isNullOrBlank() -> "跟随已绑定指令图标"
            else -> "默认流光图标"
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = inset, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(C.Tonal),
                contentAlignment = Alignment.Center,
            ) {
                CommandGlyph(
                    iconId = resolved.iconId,
                    fallback = resolved.fallbackIc,
                    color = C.OnSurface,
                    size = 20.dp,
                )
            }
            Column(Modifier.weight(1f)) {
                T("磁贴图标", Type.Body, FontWeight.Medium, C.OnSurface)
                Spacer(Modifier.height(2.dp))
                T(iconStatus, Type.Caption, color = C.OnSurfaceVar)
            }
            if (!config.iconId.isNullOrBlank() || !config.fallbackIc.isNullOrBlank()) {
                StatusPillButton("重置", primary = false) {
                    persist(config.copy(iconId = null, fallbackIc = null))
                }
            }
            StatusPillButton("更换", primary = false) {
                showIconPicker = true
            }
        }
    }

    GroupTitle("点击动作", k++)
    GroupCard(k++) {
        val actionValue = when {
            resolved.missingCommand -> "已删除"
            resolved.boundCommand != null -> if (resolved.boundCommand.auto) "自动指令" else "一键指令"
            else -> "默认事件"
        }
        val actionSub = when {
            resolved.missingCommand -> "原绑定指令已删除，请重新选择指令或恢复默认事件"
            resolved.boundCommand != null -> "点击时执行：${resolved.boundCommand.title}"
            else -> "未绑定指令，点击时触发「快速设置点击」事件"
        }
        ListRow(
            Row1(
                Ic.Tap,
                "绑定指令",
                value = actionValue,
                sub = actionSub,
                valueColor = if (resolved.missingCommand) C.Bad else C.Muted,
            ) {
                showCommandPicker = true
            },
            divider = config.stateVar.isNotBlank(),
        )

        if (config.stateVar.isNotBlank()) {
            val toggleOnClick = config.toggleStateVarOnClick
            ListRow(
                Row1(
                    Ic.Refresh,
                    "点击时自动翻转高亮变量",
                    sub = "每次点击自动在 true / false 间切换，并同步更新磁贴高亮",
                ) {
                    persist(config.copy(toggleStateVarOnClick = !toggleOnClick))
                },
                divider = false,
                trailing = {
                    LiquidToggle(
                        selected = { toggleOnClick },
                        onSelect = { on -> persist(config.copy(toggleStateVarOnClick = on)) },
                        backdrop = toggleBackdrop,
                        label = "点击时自动翻转高亮变量",
                    )
                },
            )
        }
    }

    GroupTitle("高亮状态指示", k++)
    GroupCard(k++) {
        val varValue = when {
            config.stateVar.isBlank() -> "不绑定"
            resolved.missingStateVar -> "已删除"
            resolved.active -> "高亮中"
            else -> "未激活"
        }
        val varSub = when {
            config.stateVar.isBlank() -> "全局变量为 true 或 1 时，控制中心磁贴自动高亮"
            resolved.missingStateVar -> "全局变量「${config.stateVar}」已删除，请重新选择"
            else -> "已绑定：${config.stateVar}（当前 ${resolved.stateVarCurrentValue ?: "空"}）"
        }
        ListRow(
            Row1(
                Ic.Variable,
                "高亮状态变量",
                value = varValue,
                sub = varSub,
                valueColor = when {
                    resolved.missingStateVar -> C.Bad
                    resolved.active -> C.GoodText
                    else -> C.Muted
                },
            ) {
                showVariablePicker = true
            },
            divider = false,
        )
    }

    GroupTitle("控制中心与管理", k++)
    GroupCard(k++) {
        val isAdded = config.added
        ListRow(
            Row1(
                ic = if (isAdded) Ic.Close else Ic.Plus,
                label = if (isAdded) "从系统控制中心移除" else "添加到系统控制中心",
                value = if (isAdded) "移除" else "未添加",
                sub = when {
                    isAdded -> "已添加到系统控制中心；点按取消显示，保留当前配置"
                    QuickTileInstaller.supportsOneTapAdd() -> "呼出系统弹窗，将该槽位添加到下拉控制中心"
                    else -> "查看在系统下拉控制中心手动添加磁贴的步骤"
                },
                valueColor = if (isAdded) C.Bad else C.Muted,
            ) {
                if (isAdded) {
                    showRemoveConfirm = true
                } else {
                    if (!QuickTileInstaller.supportsOneTapAdd()) {
                        if (!config.enabled) persist(config.copy(enabled = true))
                        showManualGuide = true
                    } else {
                        QuickTileInstaller.requestAdd(
                            context = ctx,
                            slot = slot,
                            label = resolved.title,
                            iconId = resolved.iconId,
                        ) { feedback ->
                            Toast.makeText(ctx, feedback.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            divider = true,
        )
        ListRow(
            Row1(
                Ic.Trash,
                "恢复默认设置",
                value = "重置",
                sub = "清空此槽位的绑定指令、图标、副标题和变量",
                valueColor = C.Bad,
            ) {
                showResetConfirm = true
            },
            divider = false,
        )
    }

    if (showCommandPicker) {
        QuickTileCommandPickerDialog(
            commands = allCommands,
            selectedCmdId = config.cmdId,
            onSelect = { chosenId ->
                persist(config.copy(cmdId = chosenId))
                showCommandPicker = false
            },
            onDismiss = { showCommandPicker = false },
        )
    }

    if (showVariablePicker) {
        QuickTileVariablePickerDialog(
            globals = globals,
            selectedVar = config.stateVar,
            onSelect = { chosenVar ->
                persist(
                    config.copy(
                        stateVar = chosenVar,
                        toggleStateVarOnClick = config.toggleStateVarOnClick && chosenVar.isNotBlank(),
                    ),
                )
                showVariablePicker = false
            },
            onDismiss = { showVariablePicker = false },
        )
    }

    if (showIconPicker) {
        IconPickerDialog(
            title = "选择磁贴图标",
            selectedIconId = config.iconId,
            selectedBuiltin = resolved.fallbackIc,
            onSelectBuiltin = { ic ->
                persist(config.copy(iconId = null, fallbackIc = ic.name))
                showIconPicker = false
            },
            onSelectCatalog = { entry ->
                persist(config.copy(iconId = entry.id, fallbackIc = null))
                showIconPicker = false
            },
            onDismiss = { showIconPicker = false },
        )
    }

    if (showManualGuide) {
        QuickTileManualGuideDialog(
            tileTitle = resolved.title,
            onDismiss = { showManualGuide = false },
        )
    }

    if (showRemoveConfirm) {
        QuickTileRemoveConfirmDialog(
            tileTitle = resolved.title,
            onConfirm = {
                QuickTileCoordinator.removeFromControlCenter(ctx, slot)
                Toast.makeText(ctx, "已从系统控制中心移除「${resolved.title}」", Toast.LENGTH_SHORT).show()
                showRemoveConfirm = false
            },
            onDismiss = { showRemoveConfirm = false },
        )
    }

    if (showResetConfirm) {
        Dialog(onDismissRequest = { showResetConfirm = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Sheet))
                    .background(C.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("恢复默认设置？", Type.Title, FontWeight.SemiBold)
                T(
                    "将清空「磁贴槽位 $slot」的名称、副标题、自定义图标、指令绑定与状态变量；不会删除已保存的一键或自动指令。",
                    Type.BodySm,
                    color = C.OnSurfaceVar,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    StatusPillButton("取消", primary = false) { showResetConfirm = false }
                    StatusPillButton("确认重置", primary = true, danger = true) {
                        QuickTileCoordinator.resetSlot(ctx, slot)
                        showResetConfirm = false
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickTileBorderedInputRow(
    label: String,
    value: String,
    placeholder: String,
    maxLength: Int,
    clearContentDesc: String,
    onValueChange: (String) -> Unit,
) {
    val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
    val fieldShape = RoundedRectangle(Corners.Md)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = inset, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        T(label, Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(fieldShape)
                .background(C.Field)
                .border(1.dp, C.Divider, fieldShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    T(placeholder, Type.BodySm, color = C.Muted, maxLines = 1)
                }
                BasicTextField(
                    value = value,
                    onValueChange = { next ->
                        if (next.length <= maxLength) onValueChange(next)
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                    cursorBrush = SolidColor(C.Primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotEmpty()) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(C.Tonal)
                        .clickable(role = Role.Button) { onValueChange("") }
                        .semantics { contentDescription = clearContentDesc },
                    contentAlignment = Alignment.Center,
                ) {
                    LineIcon(Ic.Close, C.OnSurfaceVar, 16.dp)
                }
            }
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = inset)
            .height(1.dp)
            .background(C.Divider),
    )
}

@Composable
private fun QuickTileCommandPickerDialog(
    commands: List<Cmd>,
    selectedCmdId: Long,
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filterTab by remember { mutableIntStateOf(0) } // 0=全部, 1=一键, 2=自动
    val filtered = remember(commands, query, filterTab) {
        val q = query.trim().lowercase()
        commands.filter { cmd ->
            val tabOk = when (filterTab) {
                1 -> !cmd.auto
                2 -> cmd.auto
                else -> true
            }
            tabOk && (q.isEmpty() || cmd.title.lowercase().contains(q))
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                T("选择绑定指令", Type.Title, FontWeight.SemiBold)
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = "关闭指令选择" },
                    contentAlignment = Alignment.Center,
                ) {
                    LineIcon(Ic.Close, C.Muted, 16.dp)
                }
            }

            // Search box
            val fieldShape = RoundedRectangle(Corners.Md)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(fieldShape)
                    .background(C.Field)
                    .border(1.dp, C.Divider, fieldShape)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    T("搜索一键或自动指令", Type.BodySm, color = C.Muted)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                    cursorBrush = SolidColor(C.Primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Kind filter chips
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("全部", "一键指令", "自动指令").forEachIndexed { idx, label ->
                    val chosen = filterTab == idx
                    Box(
                        Modifier
                            .clip(Capsule())
                            .background(if (chosen) C.Primary else C.Tonal)
                            .clickable(role = Role.Tab) { filterTab = idx }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        T(
                            label,
                            Type.Caption,
                            FontWeight.Medium,
                            color = if (chosen) C.OnPrimary else C.OnSurface,
                        )
                    }
                }
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QuickTileDialogOptionRow(
                    title = "默认事件（快速设置点击）",
                    subtitle = "不绑定具体指令，点击时触发「快速设置点击」触发器",
                    iconId = null,
                    fallbackIc = Ic.Grid,
                    selected = selectedCmdId == 0L,
                    onClick = { onSelect(0L) },
                )
                if (filtered.isEmpty()) {
                    T(
                        if (commands.isEmpty()) "尚未创建任何指令，可先在底部「一键指令」或「自动指令」页新建。" else "没有匹配的指令",
                        Type.BodySm,
                        color = C.OnSurfaceVar,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                } else {
                    filtered.forEach { cmd ->
                        val kindLabel = if (cmd.auto) "自动指令" else "一键指令"
                        QuickTileDialogOptionRow(
                            title = cmd.title,
                            subtitle = kindLabel,
                            iconId = cmd.iconId,
                            fallbackIc = cmd.ic,
                            selected = selectedCmdId == cmd.id,
                            onClick = { onSelect(cmd.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickTileVariablePickerDialog(
    globals: Map<String, kotlinx.serialization.json.JsonElement>,
    selectedVar: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val entries = remember(globals) { globals.entries.sortedBy { it.key } }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                T("选择高亮状态变量", Type.Title, FontWeight.SemiBold)
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = "关闭变量选择" },
                    contentAlignment = Alignment.Center,
                ) {
                    LineIcon(Ic.Close, C.Muted, 16.dp)
                }
            }
            T(
                "当绑定的全局变量值为 true 或 1 时，控制中心磁贴会呈现高亮激活态。",
                Type.Caption,
                color = C.OnSurfaceVar,
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                QuickTileDialogOptionRow(
                    title = "不绑定",
                    subtitle = "磁贴始终保持默认未激活态",
                    iconId = null,
                    fallbackIc = Ic.Close,
                    selected = selectedVar.isBlank(),
                    onClick = { onSelect("") },
                )
                if (entries.isEmpty()) {
                    T(
                        "当前还没有全局变量，可在「设置 → 数据与日志 → 变量」中创建布尔或文本全局变量。",
                        Type.BodySm,
                        color = C.OnSurfaceVar,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                } else {
                    entries.forEach { (name, value) ->
                        val truthy = QuickTileVisualResolver.isTruthy(value)
                        val formatted = QuickTileVisualResolver.formatValue(value) ?: "空"
                        QuickTileDialogOptionRow(
                            title = name,
                            subtitle = "当前值：$formatted · ${if (truthy) "高亮态" else "未激活态"}",
                            iconId = null,
                            fallbackIc = Ic.Variable,
                            selected = selectedVar == name,
                            onClick = { onSelect(name) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickTileDialogOptionRow(
    title: String,
    subtitle: String,
    iconId: String?,
    fallbackIc: Ic,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedRectangle(Corners.Md)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) C.PrimarySoft else C.Field)
            .border(1.dp, if (selected) C.Primary else C.Divider, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CommandGlyph(
            iconId = iconId,
            fallback = fallbackIc,
            color = if (selected) C.Primary else C.OnSurfaceVar,
            size = 20.dp,
        )
        Column(Modifier.weight(1f)) {
            T(
                title,
                Type.BodySm,
                FontWeight.Medium,
                color = if (selected) C.Primary else C.OnSurface,
                maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            T(subtitle, Type.Caption, color = C.OnSurfaceVar, maxLines = 1)
        }
        if (selected) {
            T("已选", Type.Caption, FontWeight.SemiBold, C.Primary)
        }
    }
}
