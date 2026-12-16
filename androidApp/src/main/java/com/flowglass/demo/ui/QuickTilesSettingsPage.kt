package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.flowglass.demo.system.quicktile.QuickTileCoordinator
import com.flowglass.demo.system.quicktile.QuickTileInstaller
import com.flowglass.demo.system.quicktile.QuickTileResolvedState
import com.flowglass.demo.system.quicktile.QuickTileSlotConfig
import com.flowglass.demo.system.quicktile.QuickTileStore
import com.flowglass.demo.system.quicktile.QuickTileVisualResolver
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/**
 * Flat full-width Quick Settings tile manager (`SettingsPage.QuickTiles`) supporting 9 tile slots.
 *
 * Displays a compact control-center preview strip for enabled slots, an active slot list with
 * one-tap Android 13+ add buttons, and expandable slots 4..9 kept disabled until requested.
 */
@Composable
internal fun QuickTilesPage(state: AppState) {
    val ctx = LocalContext.current
    val storeRev by QuickTileStore.revision.collectAsState()
    var manualGuideTitle by remember { mutableStateOf<String?>(null) }
    var pendingRemove by remember { mutableStateOf<Pair<Int, String>?>(null) }

    val slots = remember(storeRev) { QuickTileStore.loadAll(ctx) }
    val commandsById = remember(state.oneTaps.toList(), state.autoCmds.toList()) {
        (state.oneTaps + state.autoCmds).associateBy { it.id }
    }
    val globals = state.engineGlobals
    val resolvedList = remember(slots, commandsById, globals) {
        slots.map { slot -> slot to QuickTileVisualResolver.resolve(slot, commandsById, globals) }
    }
    val enabledPairs = remember(resolvedList) { resolvedList.filter { it.first.enabled } }
    val disabledPairs = remember(resolvedList) { resolvedList.filterNot { it.first.enabled } }
    val supportsOneTapAdd = remember { QuickTileInstaller.supportsOneTapAdd() }

    fun openEditor(slot: Int) {
        state.activeQuickTileSlot = slot
        state.settingsPage = SettingsPage.QuickTileEditor
    }

    fun requestAddToSystem(slot: Int, resolved: QuickTileResolvedState) {
        if (!supportsOneTapAdd) {
            manualGuideTitle = resolved.title
            return
        }
        QuickTileInstaller.requestAdd(
            context = ctx,
            slot = slot,
            label = resolved.title,
            iconId = resolved.iconId,
        ) { feedback ->
            AppFeedback.show(feedback.message)
        }
    }

    var k = 0
    if (enabledPairs.isNotEmpty()) {
        QuickTilePreviewStrip(
            items = enabledPairs,
            onSelect = { openEditor(it) },
        )
    }

    GroupTitle("已启用槽位（${enabledPairs.size}/${slots.size}）", k++)
    GroupCard(k++) {
        if (enabledPairs.isEmpty()) {
            val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
            T(
                "当前没有启用的磁贴槽位，请从下方开启任意槽位。",
                Type.BodySm,
                color = C.OnSurfaceVar,
                modifier = Modifier.padding(horizontal = inset, vertical = 14.dp),
            )
        } else {
            enabledPairs.forEachIndexed { idx, (config, resolved) ->
                val isAdded = config.added
                QuickTileSlotListRow(
                    config = config,
                    resolved = resolved,
                    divider = idx < enabledPairs.lastIndex,
                    trailingLabel = when {
                        isAdded -> "移除"
                        supportsOneTapAdd -> "添加"
                        else -> null
                    },
                    trailingDanger = isAdded,
                    onTrailingClick = {
                        if (isAdded) {
                            pendingRemove = config.slot to resolved.title
                        } else {
                            requestAddToSystem(config.slot, resolved)
                        }
                    },
                    onClick = { openEditor(config.slot) },
                )
            }
        }
    }

    if (disabledPairs.isNotEmpty()) {
        GroupTitle("可扩充槽位（${disabledPairs.size}）", k++)
        GroupCard(k++) {
            disabledPairs.forEachIndexed { idx, (config, resolved) ->
                QuickTileSlotListRow(
                    config = config,
                    resolved = resolved,
                    divider = idx < disabledPairs.lastIndex,
                    trailingLabel = "启用",
                    trailingDanger = false,
                    onTrailingClick = {
                        QuickTileCoordinator.saveSlot(ctx, config.copy(enabled = true))
                        openEditor(config.slot)
                    },
                    onClick = {
                        QuickTileCoordinator.saveSlot(ctx, config.copy(enabled = true))
                        openEditor(config.slot)
                    },
                )
            }
        }
    }

    QuickTileFooterNotes(
        notes = listOf(
            "最多支持 9 个独立控制中心磁贴；槽位 1–3 默认启用，槽位 4–9 按需启用，不污染系统编辑列表。",
            "点按任意槽位可自定义图标、副标题、绑定指令、高亮状态变量及点击自动翻转；所有修改即时生效并随备份导出。",
        ),
    )

    var lastManualGuideTitle by remember { mutableStateOf<String?>(null) }
    manualGuideTitle?.let { lastManualGuideTitle = it }
    lastManualGuideTitle?.let { title ->
        QuickTileManualGuideDialog(
            show = manualGuideTitle != null,
            tileTitle = title,
            onDismiss = { manualGuideTitle = null },
        )
    }

    var lastPendingRemove by remember { mutableStateOf<Pair<Int, String>?>(null) }
    pendingRemove?.let { lastPendingRemove = it }
    lastPendingRemove?.let { (slotNum, tileTitle) ->
        QuickTileRemoveConfirmDialog(
            show = pendingRemove != null,
            tileTitle = tileTitle,
            onConfirm = {
                QuickTileCoordinator.removeFromControlCenter(ctx, slotNum)
                AppFeedback.show("已从系统控制中心移除「$tileTitle」")
                pendingRemove = null
            },
            onDismiss = { pendingRemove = null },
        )
    }
}

@Composable
private fun QuickTilePreviewStrip(
    items: List<Pair<QuickTileSlotConfig, QuickTileResolvedState>>,
    onSelect: (Int) -> Unit,
) {
    val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(
            "控制中心预览（点按磁贴编辑）",
            Type.Caption,
            FontWeight.Medium,
            C.OnSurfaceVar,
            Modifier.padding(horizontal = inset),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = inset),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items.forEach { (config, resolved) ->
                QuickTileVisualPill(
                    slot = config.slot,
                    title = resolved.title,
                    subtitle = resolved.subtitle,
                    iconId = resolved.iconId,
                    fallbackIc = resolved.fallbackIc,
                    active = resolved.active,
                    modifier = Modifier
                        .width(152.dp)
                        .clickable(role = Role.Button) { onSelect(config.slot) }
                        .semantics { contentDescription = "预览磁贴槽位 ${config.slot}" },
                )
            }
        }
    }
}

@Composable
internal fun QuickTileVisualPill(
    slot: Int,
    title: String,
    subtitle: String,
    iconId: String?,
    fallbackIc: Ic = Ic.Grid,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedRectangle(Corners.Card)
    val bg = if (active) C.Primary else C.Tonal
    val titleColor = if (active) C.OnPrimary else C.OnSurface
    val subColor = if (active) C.OnPrimary.copy(alpha = 0.80f) else C.OnSurfaceVar
    val iconColor = if (active) C.OnPrimary else C.OnSurface
    val badgeBg = if (active) C.OnPrimary.copy(alpha = 0.18f) else C.Field

    Row(
        modifier = modifier
            .height(64.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, if (active) C.Primary else C.Divider, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center,
        ) {
            CommandGlyph(
                iconId = iconId,
                fallback = fallbackIc,
                color = iconColor,
                size = 20.dp,
            )
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(
                    title,
                    Type.BodySm,
                    FontWeight.SemiBold,
                    titleColor,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(4.dp))
                T("#$slot", Type.Caption, color = subColor, maxLines = 1)
            }
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                T(subtitle, Type.Caption, color = subColor, maxLines = 1)
            }
        }
    }
}

@Composable
private fun QuickTileSlotListRow(
    config: QuickTileSlotConfig,
    resolved: QuickTileResolvedState,
    divider: Boolean,
    trailingLabel: String?,
    trailingDanger: Boolean,
    onTrailingClick: () -> Unit,
    onClick: () -> Unit,
) {
    val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
    val hasWarning = resolved.enabled && (resolved.missingCommand || resolved.missingStateVar)
    val summary = remember(config, resolved) {
        QuickTileVisualResolver.summaryLine(config, resolved)
    }
    val iconBg = when {
        !resolved.enabled -> C.Field
        hasWarning -> C.BadSoft
        resolved.active -> C.PrimarySoft
        else -> C.Tonal
    }
    val iconTint = when {
        !resolved.enabled -> C.Muted
        hasWarning -> C.Bad
        resolved.active -> C.Primary
        else -> C.OnSurfaceVar
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = inset, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClick = onClick)
                    .semantics { contentDescription = "编辑槽位 ${config.slot}" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    CommandGlyph(
                        iconId = resolved.iconId,
                        fallback = resolved.fallbackIc,
                        color = iconTint,
                        size = 20.dp,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        T(
                            resolved.title,
                            Type.Body,
                            FontWeight.Medium,
                            color = if (resolved.enabled) C.OnSurface else C.OnSurfaceVar,
                            maxLines = 1,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Box(
                            Modifier
                                .clip(Capsule())
                                .background(C.Field)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            T("槽位 ${config.slot}", Type.Caption, color = C.OnSurfaceVar, maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    T(
                        summary,
                        Type.Caption,
                        color = if (hasWarning) C.Bad else C.OnSurfaceVar,
                        maxLines = 1,
                    )
                }
            }

            if (trailingLabel != null) {
                StatusPillButton(
                    text = trailingLabel,
                    primary = false,
                    danger = trailingDanger,
                    onClick = onTrailingClick,
                )
            }
            LineIcon(Ic.ChevronRight, C.Muted, 16.dp)
        }
        if (divider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = inset)
                    .height(1.dp)
                    .background(C.Divider),
            )
        }
    }
}

@Composable
internal fun QuickTileFooterNotes(notes: List<String>) {
    val inset = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = inset, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        notes.forEach { note ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                T("•", Type.Caption, color = C.OnSurfaceVar)
                T(note, Type.Caption, color = C.OnSurfaceVar, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun QuickTileManualGuideDialog(
    show: Boolean,
    tileTitle: String,
    onDismiss: () -> Unit,
) {
    AppDialog(show = show,onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T("添加到系统控制中心", Type.Title, FontWeight.SemiBold)
            T(
                "1. 从屏幕顶部下拉展开系统快捷设置（控制中心）。\n2. 点击右上角编辑按钮，在底部未添加磁贴中找到「$tileTitle」并拖入常用区域。",
                Type.BodySm,
                color = C.OnSurfaceVar,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                StatusPillButton("知道了", primary = true, onClick = onDismiss)
            }
        }
    }
}

@Composable
internal fun QuickTileRemoveConfirmDialog(
    show: Boolean,
    tileTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(show = show,onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T("从系统控制中心移除？", Type.Title, FontWeight.SemiBold)
            T(
                "将从系统下拉控制中心取消显示「$tileTitle」（同时停用该槽位组件）。已配置的图标、绑定指令与高亮变量都会完整保留，随时可重新添加。",
                Type.BodySm,
                color = C.OnSurfaceVar,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                StatusPillButton("取消", primary = false, onClick = onDismiss)
                StatusPillButton("确认移除", primary = true, danger = true, onClick = onConfirm)
            }
        }
    }
}
