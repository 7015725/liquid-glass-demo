package com.flowglass.demo.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.demo.liquid.LiquidSlider
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.quickpanel.QuickPanelBehavior
import com.flowglass.demo.system.quickpanel.QuickPanelGrid
import com.flowglass.demo.system.quickpanel.QuickPanelLayoutMath
import com.flowglass.demo.system.quickpanel.QuickPanelOverlay
import com.flowglass.demo.system.quickpanel.QuickPanelPosition
import com.flowglass.demo.system.quickpanel.QuickPanelPreset
import com.flowglass.demo.system.quickpanel.QuickPanelSlot
import com.flowglass.demo.system.quickpanel.QuickPanelStore
import com.flowglass.demo.system.quickpanel.resolveQuickPanelIc
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.RoundedRectangle
import kotlin.math.roundToInt

/**
 * Full editor for a single Quick Panel preset (`SettingsPage.QuickPanelEditor`).
 * Persists changes atomically to [QuickPanelStore] on every edit.
 */
@Composable
internal fun QuickPanelEditorPage(state: AppState) {
    val ctx = LocalContext.current
    val panelId = state.activeQuickPanelId
    var preset by remember(panelId) {
        mutableStateOf(
            panelId?.let { QuickPanelStore.find(ctx, it) }
                ?: QuickPanelStore.load(ctx).firstOrNull(),
        )
    }
    var nameDraft by remember(preset?.id) { mutableStateOf(preset?.name.orEmpty()) }
    var pickingPanelIcon by remember { mutableStateOf(false) }
    var editingSlotIndex by remember { mutableStateOf<Int?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    val current = preset
    if (current == null) {
        EmptyState(
            ic = Ic.Grid,
            title = "未找到该快捷面板",
            hint = "该预设可能已被删除，请返回重新选择或新建。",
            actionLabel = "返回列表",
            onAction = { state.settingsPage = SettingsPage.QuickPanels },
        )
        return
    }

    val oneTaps = remember(state.oneTaps.toList()) { state.oneTaps.toList() }
    val oneTapMap = remember(oneTaps) { oneTaps.associateBy { it.id } }

    fun persist(next: QuickPanelPreset) {
        val clean = next.sanitized()
        preset = clean
        QuickPanelStore.upsert(ctx, clean)
    }

    var k = 0
    val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp

    GroupTitle("基本设置", k++)
    GroupCard(k++) {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp)) {
            T("快捷面板名称", Type.Label, FontWeight.Medium, C.OnSurfaceVar)
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Field)
                    .border(1.dp, C.Divider, RoundedRectangle(Corners.Md))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (nameDraft.isEmpty()) {
                    T("输入快捷面板名称", Type.Body, color = C.Muted)
                }
                BasicTextField(
                    value = nameDraft,
                    onValueChange = { raw ->
                        val next = raw.take(32)
                        nameDraft = next
                        if (next.isNotBlank()) {
                            persist(current.copy(name = next))
                        }
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                    cursorBrush = SolidColor(C.Primary),
                    modifier = Modifier.fillMaxWidth().testTag("quick-panel-name-input"),
                )
            }
        }
        RowDivider()
        ListRow(
            Row1(
                resolveQuickPanelIc(current.fallbackIc, Ic.Grid),
                "面板图标",
                sub = "显示在快捷面板标题栏与预设列表",
            ) { pickingPanelIcon = true },
            divider = true,
            trailing = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(RoundedRectangle(Corners.Md))
                            .background(C.Tonal),
                        contentAlignment = Alignment.Center,
                    ) {
                        CommandGlyph(
                            iconId = current.iconId,
                            fallback = resolveQuickPanelIc(current.fallbackIc, Ic.Grid),
                            color = C.OnSurface,
                            size = 20.dp,
                        )
                    }
                    StatusPillButton("更换", primary = false) { pickingPanelIcon = true }
                }
            },
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp)) {
            T("网格尺寸", Type.Label, FontWeight.Medium, C.OnSurfaceVar)
            Spacer(Modifier.height(8.dp))
            val grids = QuickPanelGrid.entries
            FilterChips(
                items = grids.map { it.label },
                selected = grids.indexOf(current.grid),
                onSelect = { idx -> persist(current.withGrid(grids[idx])) },
            )
            Spacer(Modifier.height(6.dp))
            T(
                "当前共 ${current.grid.capacity} 个格子；缩小网格后再切回大网格会保留原槽位配置。",
                Type.Caption,
                color = C.OnSurfaceVar,
            )
        }
    }

    GroupTitle("宫格动作（已绑 ${current.boundCount()}/${current.grid.capacity}）", k++)
    GroupCard(k++) {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 14.dp)) {
            T(
                "点按任意格子绑定一键指令，并可单独自定义格子图标与名称。",
                Type.Caption,
                color = C.OnSurfaceVar,
            )
            Spacer(Modifier.height(12.dp))
            QuickPanelEditorGrid(
                preset = current,
                oneTapMap = oneTapMap,
                onClickSlot = { slotIndex -> editingSlotIndex = slotIndex },
            )
        }
    }

    GroupTitle("屏幕位置", k++)
    GroupCard(k++) {
        Column(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 14.dp)) {
            val posPresets = listOf(
                "中下（默认）" to QuickPanelPosition.LowerCenter,
                "居中" to QuickPanelPosition.Center,
                "左下" to QuickPanelPosition.BottomLeft,
                "右下" to QuickPanelPosition.BottomRight,
                "中上" to QuickPanelPosition.UpperCenter,
            )
            val matchedPresetIdx = posPresets.indexOfFirst { (_, pos) ->
                kotlin.math.abs(pos.xPercent - current.position.xPercent) < 0.02f &&
                    kotlin.math.abs(pos.yPercent - current.position.yPercent) < 0.02f
            }
            FilterChips(
                items = posPresets.map { it.first },
                selected = matchedPresetIdx,
                onSelect = { idx -> persist(current.copy(position = posPresets[idx].second)) },
            )
            Spacer(Modifier.height(14.dp))
            QuickPanelPositionCanvas(
                preset = current,
                onChangePosition = { pos -> persist(current.copy(position = pos)) },
            )
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("水平位置（0%–100%）", Type.Body, FontWeight.Medium)
                T("${(current.position.xPercent * 100f).roundToInt()}%", Type.Body, color = C.Primary, tabular = true)
            }
            Spacer(Modifier.height(4.dp))
            LiquidSlider(
                value = current.position.xPercent * 100f,
                onValueChange = { pct ->
                    persist(current.copy(position = current.position.copy(xPercent = pct / 100f)))
                },
                valueRange = 0f..100f,
                backdrop = LocalGlassBackdrop.current,
                tag = "quick-panel-pos-x",
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("垂直位置（0%–100%）", Type.Body, FontWeight.Medium)
                T("${(current.position.yPercent * 100f).roundToInt()}%", Type.Body, color = C.Primary, tabular = true)
            }
            Spacer(Modifier.height(4.dp))
            LiquidSlider(
                value = current.position.yPercent * 100f,
                onValueChange = { pct ->
                    persist(current.copy(position = current.position.copy(yPercent = pct / 100f)))
                },
                valueRange = 0f..100f,
                backdrop = LocalGlassBackdrop.current,
                tag = "quick-panel-pos-y",
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("面板宽度（64%–96%）", Type.Body, FontWeight.Medium)
                T("${current.behavior.widthPercent}%", Type.Body, color = C.Primary, tabular = true)
            }
            Spacer(Modifier.height(4.dp))
            LiquidSlider(
                value = current.behavior.widthPercent.toFloat(),
                onValueChange = { pct ->
                    persist(current.copy(behavior = current.behavior.copy(widthPercent = pct.roundToInt())))
                },
                valueRange = QuickPanelBehavior.MIN_WIDTH_PERCENT.toFloat()..QuickPanelBehavior.MAX_WIDTH_PERCENT.toFloat(),
                backdrop = LocalGlassBackdrop.current,
                tag = "quick-panel-width",
            )
        }
    }

    GroupTitle("交互与显示", k++)
    GroupCard(k++) {
        val toggleBackdrop = LocalGlassBackdrop.current ?: rememberLayerBackdrop()
        val closeOnAction = current.behavior.closeOnAction
        ListRow(
            Row1(
                Ic.Check,
                "点击动作后自动关闭",
                sub = "触发一键指令后立即收起快捷面板（推荐开启）",
            ) {
                persist(current.copy(behavior = current.behavior.copy(closeOnAction = !closeOnAction)))
            },
            divider = true,
            trailing = {
                LiquidToggle(
                    selected = { closeOnAction },
                    onSelect = { on ->
                        persist(current.copy(behavior = current.behavior.copy(closeOnAction = on)))
                    },
                    backdrop = toggleBackdrop,
                    label = "点击动作后自动关闭",
                )
            },
        )
        val dimBackdrop = current.behavior.dimBackdrop
        ListRow(
            Row1(
                Ic.Layers,
                "外部背景轻度压暗",
                sub = "突出快捷面板并提示点击外部空白可关闭",
            ) {
                persist(current.copy(behavior = current.behavior.copy(dimBackdrop = !dimBackdrop)))
            },
            divider = true,
            trailing = {
                LiquidToggle(
                    selected = { dimBackdrop },
                    onSelect = { on ->
                        persist(current.copy(behavior = current.behavior.copy(dimBackdrop = on)))
                    },
                    backdrop = toggleBackdrop,
                    label = "外部背景轻度压暗",
                )
            },
        )
        val showLabels = current.behavior.showLabels
        ListRow(
            Row1(
                Ic.Edit,
                "显示格子名称",
                sub = "5×5 紧凑布局时可关闭以仅显示图标",
            ) {
                persist(current.copy(behavior = current.behavior.copy(showLabels = !showLabels)))
            },
            divider = false,
            trailing = {
                LiquidToggle(
                    selected = { showLabels },
                    onSelect = { on ->
                        persist(current.copy(behavior = current.behavior.copy(showLabels = on)))
                    },
                    backdrop = toggleBackdrop,
                    label = "显示格子名称",
                )
            },
        )
    }

    GroupTitle("预览与管理", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Play,
                "在当前屏幕预览",
                sub = "以真实悬浮窗展示当前布局与屏幕位置",
            ) {
                if (!Settings.canDrawOverlays(ctx)) {
                    Toast.makeText(ctx, "请先授予悬浮窗权限后再预览", Toast.LENGTH_SHORT).show()
                    runCatching {
                        ctx.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${ctx.packageName}"),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                } else {
                    QuickPanelOverlay.showPreview(ctx, current, oneTapMap)
                }
            },
            divider = true,
        )
        ListRow(
            Row1(
                Ic.Copy,
                "复制此预设",
                sub = "创建一份独立副本继续微调",
            ) {
                val copied = QuickPanelStore.duplicate(ctx, current.id)
                if (copied != null) {
                    state.activeQuickPanelId = copied.id
                    Toast.makeText(ctx, "已复制为「${copied.name}」", Toast.LENGTH_SHORT).show()
                }
            },
            divider = true,
        )
        ListRow(
            Row1(
                Ic.Trash,
                "删除此预设",
                value = "删除",
                sub = "仅移除快捷面板配置，不会删除已有的一键指令",
                valueColor = C.Bad,
            ) { confirmDelete = true },
            divider = false,
        )
    }

    NoteCard(
        index = k,
        text = "外观当前自动跟随应用主题（Miuix / 液态玻璃与深浅色）；所有更改会自动保存。",
    )

    if (pickingPanelIcon) {
        IconPickerDialog(
            title = "选择面板图标",
            selectedIconId = current.iconId,
            selectedBuiltin = resolveQuickPanelIc(current.fallbackIc, Ic.Grid),
            onSelectBuiltin = { ic -> persist(current.copy(iconId = null, fallbackIc = ic.name)) },
            onSelectCatalog = { entry -> persist(current.copy(iconId = entry.id)) },
            onDismiss = { pickingPanelIcon = false },
        )
    }

    val activeSlotIndex = editingSlotIndex
    if (activeSlotIndex != null) {
        val slot = current.visibleSlots().getOrElse(activeSlotIndex) { QuickPanelSlot(activeSlotIndex) }
        QuickPanelSlotDialog(
            slot = slot,
            oneTaps = oneTaps,
            onSave = { updated ->
                persist(current.withSlot(updated))
                editingSlotIndex = null
            },
            onDismiss = { editingSlotIndex = null },
        )
    }

    if (confirmDelete) {
        Dialog(onDismissRequest = { confirmDelete = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Sheet))
                    .background(C.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("删除快捷面板？", Type.Title, FontWeight.SemiBold)
                T(
                    "确定删除「${current.name}」吗？引用该预设的指令需要重新选择面板，已绑定的一键指令不会被删除。",
                    Type.BodySm,
                    color = C.OnSurfaceVar,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    StatusPillButton("取消", primary = false) { confirmDelete = false }
                    StatusPillButton("确认删除", primary = true, danger = true) {
                        QuickPanelStore.delete(ctx, current.id)
                        confirmDelete = false
                        state.activeQuickPanelId = null
                        state.settingsPage = SettingsPage.QuickPanels
                    }
                }
            }
        }
    }
}

@Composable
private fun RowDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .height(1.dp)
            .background(C.Divider),
    )
}

@Composable
private fun QuickPanelEditorGrid(
    preset: QuickPanelPreset,
    oneTapMap: Map<Long, Cmd>,
    onClickSlot: (Int) -> Unit,
) {
    val span = preset.grid.span
    val slots = remember(preset) { preset.visibleSlots() }
    val compact = span >= 4
    val gap = if (span >= 5) 6.dp else 8.dp
    val tileHeight = when {
        span >= 5 -> 60.dp
        span == 4 -> 68.dp
        else -> 78.dp
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedRectangle(Corners.Card))
            .background(C.Field)
            .border(1.dp, C.Divider, RoundedRectangle(Corners.Card))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        for (r in 0 until span) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                for (c in 0 until span) {
                    val slot = slots[r * span + c]
                    val cmd = if (slot.isBound) oneTapMap[slot.cmdId] else null
                    val missing = slot.isBound && cmd == null
                    val label = when {
                        !slot.isBound -> ""
                        missing -> slot.label.ifBlank { "已删除" }
                        slot.label.isNotBlank() -> slot.label
                        else -> cmd?.title.orEmpty()
                    }
                    val shape = RoundedRectangle(Corners.Md)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(tileHeight)
                            .clip(shape)
                            .background(if (slot.isBound) C.Card else C.Bg)
                            .border(1.dp, C.Divider, shape)
                            .clickable(role = Role.Button) { onClickSlot(slot.index) }
                            .semantics {
                                contentDescription = if (slot.isBound) {
                                    "格子 ${slot.index + 1}：$label"
                                } else {
                                    "配置格子 ${slot.index + 1}"
                                }
                            }
                            .testTag("editor-slot-${slot.index}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!slot.isBound) {
                            LineIcon(Ic.Plus, C.Muted, if (compact) 16.dp else 20.dp)
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            ) {
                                CommandGlyph(
                                    iconId = slot.iconId ?: cmd?.iconId,
                                    fallback = slot.fallbackIc?.let { resolveQuickPanelIc(it, Ic.Tap) }
                                        ?: cmd?.ic
                                        ?: Ic.Tap,
                                    color = if (missing) C.Muted else C.OnSurface,
                                    size = if (compact) 20.dp else 24.dp,
                                )
                                if (label.isNotEmpty()) {
                                    Spacer(Modifier.height(3.dp))
                                    T(
                                        label,
                                        Type.Caption,
                                        color = if (missing) C.Bad else C.OnSurfaceVar,
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPanelPositionCanvas(
    preset: QuickPanelPreset,
    onChangePosition: (QuickPanelPosition) -> Unit,
) {
    val density = LocalDensity.current
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        T("拖动下方预览框即可自定义屏幕位置", Type.Caption, color = C.OnSurfaceVar)
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints(
            Modifier
                .width(136.dp)
                .height(256.dp)
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Field)
                .border(1.dp, C.Divider, RoundedRectangle(Corners.Card))
                .testTag("quick-panel-pos-canvas"),
        ) {
            val containerW = constraints.maxWidth
            val containerH = constraints.maxHeight
            val padPx = with(density) { 8.dp.roundToPx() }
            val topPadPx = with(density) { 16.dp.roundToPx() }
            val bottomPadPx = with(density) { 14.dp.roundToPx() }
            val boxW = ((containerW - padPx * 2) * (preset.behavior.widthPercent / 100f)).roundToInt().coerceAtLeast(48)
            val boxH = (boxW * 0.85f).roundToInt().coerceIn(48, containerH / 2)
            val (ox, oy) = QuickPanelLayoutMath.computeOffsetPx(
                containerW = containerW,
                containerH = containerH,
                panelW = boxW,
                panelH = boxH,
                insetLeft = padPx,
                insetTop = topPadPx,
                insetRight = padPx,
                insetBottom = bottomPadPx,
                xPercent = preset.position.xPercent,
                yPercent = preset.position.yPercent,
            )
            var dragX by remember(ox) { mutableStateOf(ox.toFloat()) }
            var dragY by remember(oy) { mutableStateOf(oy.toFloat()) }

            val panelWidthDp = with(density) { boxW.toDp() }
            val panelHeightDp = with(density) { boxH.toDp() }
            Box(
                Modifier
                    .offset { IntOffset(ox, oy) }
                    .width(panelWidthDp)
                    .height(panelHeightDp)
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.PrimarySoft)
                    .border(1.5.dp, C.Primary, RoundedRectangle(Corners.Md))
                    .pointerInput(containerW, containerH, boxW, boxH) {
                        detectDragGestures(
                            onDragStart = {
                                dragX = ox.toFloat()
                                dragY = oy.toFloat()
                            },
                        ) { change, dragAmount ->
                            change.consume()
                            dragX += dragAmount.x
                            dragY += dragAmount.y
                            onChangePosition(
                                QuickPanelLayoutMath.percentFromOffsetPx(
                                    containerW = containerW,
                                    containerH = containerH,
                                    panelW = boxW,
                                    panelH = boxH,
                                    insetLeft = padPx,
                                    insetTop = topPadPx,
                                    insetRight = padPx,
                                    insetBottom = bottomPadPx,
                                    offsetX = dragX,
                                    offsetY = dragY,
                                ),
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                T(preset.grid.label, Type.Caption, FontWeight.SemiBold, C.Primary)
            }
        }
    }
}

@Composable
private fun QuickPanelSlotDialog(
    slot: QuickPanelSlot,
    oneTaps: List<Cmd>,
    onSave: (QuickPanelSlot) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedCmdId by remember(slot) { mutableStateOf(slot.cmdId) }
    var customLabel by remember(slot) { mutableStateOf(slot.label) }
    var customIconId by remember(slot) { mutableStateOf(slot.iconId) }
    var customFallbackIc by remember(slot) { mutableStateOf(slot.fallbackIc) }
    var pickingIcon by remember { mutableStateOf(false) }

    val selectedCmd = remember(selectedCmdId, oneTaps) { oneTaps.firstOrNull { it.id == selectedCmdId } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .heightIn(max = 620.dp)
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(16.dp),
        ) {
            SheetTopBar(title = "配置格子 #${slot.index + 1}", onClose = onDismiss)
            Spacer(Modifier.height(10.dp))
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    T("绑定一键指令", Type.Label, FontWeight.Medium, C.OnSurfaceVar)
                    if (oneTaps.isEmpty()) {
                        T(
                            "还没有一键指令，请先在底部「一键指令」页创建后再绑定。",
                            Type.Caption,
                            color = C.Muted,
                        )
                    } else {
                        oneTaps.forEach { cmd ->
                            val picked = cmd.id == selectedCmdId
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedRectangle(Corners.Md))
                                    .background(if (picked) C.PrimarySoft else C.Field)
                                    .clickable(role = Role.Button) { selectedCmdId = cmd.id }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CommandGlyph(
                                    iconId = cmd.iconId,
                                    fallback = cmd.ic,
                                    color = if (picked) C.Primary else C.OnSurfaceVar,
                                    size = 20.dp,
                                )
                                T(
                                    cmd.title,
                                    Type.BodySm,
                                    color = if (picked) C.Primary else C.OnSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                if (picked) T("已选", Type.Caption, color = C.Primary)
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    T("自定义显示名称（留空跟随指令名）", Type.Label, FontWeight.Medium, C.OnSurfaceVar)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(RoundedRectangle(Corners.Md))
                            .background(C.Field)
                            .border(1.dp, C.Divider, RoundedRectangle(Corners.Md))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (customLabel.isEmpty()) {
                            T(selectedCmd?.title ?: "输入自定义名称", Type.BodySm, color = C.Muted)
                        }
                        BasicTextField(
                            value = customLabel,
                            onValueChange = { customLabel = it.take(24) },
                            singleLine = true,
                            textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                            cursorBrush = SolidColor(C.Primary),
                            modifier = Modifier.fillMaxWidth().testTag("slot-label-input"),
                        )
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedRectangle(Corners.Md))
                            .background(C.Tonal),
                        contentAlignment = Alignment.Center,
                    ) {
                        CommandGlyph(
                            iconId = customIconId ?: selectedCmd?.iconId,
                            fallback = customFallbackIc?.let { resolveQuickPanelIc(it, Ic.Tap) }
                                ?: selectedCmd?.ic
                                ?: Ic.Tap,
                            color = C.OnSurface,
                            size = 20.dp,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        T("格子图标", Type.BodySm, FontWeight.Medium)
                        T(
                            if (customIconId != null || customFallbackIc != null) "已自定义图标" else "跟随一键指令图标",
                            Type.Caption,
                            color = C.OnSurfaceVar,
                        )
                    }
                    if (customIconId != null || customFallbackIc != null) {
                        StatusPillButton("重置", primary = false) {
                            customIconId = null
                            customFallbackIc = null
                        }
                    }
                    StatusPillButton("选图标", primary = false) { pickingIcon = true }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (slot.isBound) {
                    StatusPillButton("清空", primary = false, danger = true) {
                        onSave(QuickPanelSlot(index = slot.index))
                    }
                }
                StatusPillButton("保存", primary = true, enabled = selectedCmdId > 0L) {
                    onSave(
                        QuickPanelSlot(
                            index = slot.index,
                            cmdId = selectedCmdId,
                            label = customLabel,
                            iconId = customIconId,
                            fallbackIc = customFallbackIc,
                        ),
                    )
                }
            }
        }
    }

    if (pickingIcon) {
        IconPickerDialog(
            title = "选择格子图标",
            selectedIconId = customIconId,
            selectedBuiltin = customFallbackIc?.let { resolveQuickPanelIc(it, Ic.Tap) } ?: selectedCmd?.ic,
            onSelectBuiltin = { ic ->
                customIconId = null
                customFallbackIc = ic.name
            },
            onSelectCatalog = { entry ->
                customIconId = entry.id
                customFallbackIc = null
            },
            onDismiss = { pickingIcon = false },
        )
    }
}
