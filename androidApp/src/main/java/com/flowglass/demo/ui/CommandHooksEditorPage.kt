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
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference

private enum class HookSlot(
    val title: String,
    val description: String,
    val autoOnly: Boolean = false,
    val manualOnly: Boolean = false,
) {
    ON_ENABLED("被启用时", "当该自动指令从关闭切换为启用时执行", autoOnly = true),
    ON_DISABLED("被禁用时", "当该自动指令从启用切换为关闭时执行", autoOnly = true),
    ON_DELETED("被删除时", "当该自动指令被删除时执行", autoOnly = true),
    ON_UPDATED("更新时", "当编辑该自动指令并退出保存（有内容变化）时执行", autoOnly = true),
    ON_START("开始时", "当该一键指令开始执行时触发", manualOnly = true),
    ON_STOPPED("被停止时", "当运行中的指令被手动停止时执行"),
}

/**
 * Full-screen editor sub-page for lifecycle hooks.
 * Auto commands expose 5 lifecycle groups (onEnabled/onDisabled/onDeleted/onUpdated/onStopped).
 * Manual (one-tap) commands strictly expose 2 groups (onStart/onStopped).
 */
@Composable
internal fun CommandHooksEditorPage(
    state: AppState,
    cmd: Cmd,
    onAuthorization: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val slots = remember(cmd.auto) {
        if (cmd.auto) {
            listOf(
                HookSlot.ON_ENABLED,
                HookSlot.ON_DISABLED,
                HookSlot.ON_DELETED,
                HookSlot.ON_UPDATED,
                HookSlot.ON_STOPPED,
            )
        } else {
            listOf(
                HookSlot.ON_START,
                HookSlot.ON_STOPPED,
            )
        }
    }
    var pickingSlot by remember { mutableStateOf<HookSlot?>(null) }

    BackHandler(enabled = true) {
        if (pickingSlot != null) pickingSlot = null else onBack()
    }

    fun groupFor(hooks: HooksConfig, slot: HookSlot): HookGroupConfig = when (slot) {
        HookSlot.ON_ENABLED -> hooks.onEnabled
        HookSlot.ON_DISABLED -> hooks.onDisabled
        HookSlot.ON_DELETED -> hooks.onDeleted
        HookSlot.ON_UPDATED -> hooks.onUpdated
        HookSlot.ON_STOPPED -> hooks.onStopped
        HookSlot.ON_START -> hooks.onStart
    }

    fun updateSlot(slot: HookSlot, transform: (HookGroupConfig) -> HookGroupConfig) {
        val h = state.find(cmd.id)?.hooks ?: cmd.hooks
        val updated = when (slot) {
            HookSlot.ON_ENABLED -> h.copy(onEnabled = transform(h.onEnabled))
            HookSlot.ON_DISABLED -> h.copy(onDisabled = transform(h.onDisabled))
            HookSlot.ON_DELETED -> h.copy(onDeleted = transform(h.onDeleted))
            HookSlot.ON_UPDATED -> h.copy(onUpdated = transform(h.onUpdated))
            HookSlot.ON_STOPPED -> h.copy(onStopped = transform(h.onStopped))
            HookSlot.ON_START -> h.copy(onStart = transform(h.onStart))
        }
        state.setHooksConfig(cmd.id, updated)
    }

    fun editHookAction(slot: HookSlot, item: CommandItem) {
        state.openComponentEditor(
            cmdId = cmd.id,
            section = CommandSection.ACTIONS,
            item = item,
            customCommit = { saved ->
                updateSlot(slot) { g ->
                    g.copy(actions = g.actions.map { if (it.id == saved.id) saved else it })
                }
            },
        )
    }

    fun addHookOption(slot: HookSlot, option: CommandOption) {
        val meta = option.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
        val needsParams = meta != null && meta.params.isNotEmpty()
        if (needsParams) {
            state.startComponentDraft(
                cmdId = cmd.id,
                section = CommandSection.ACTIONS,
                option = option,
                customCommit = { created ->
                    updateSlot(slot) { g -> g.copy(actions = g.actions + created) }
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
            updateSlot(slot) { g -> g.copy(actions = g.actions + created) }
        }
    }

    Box(Modifier.fillMaxSize().background(C.Bg).testTag("command-hooks-editor")) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            DetailTopBar(
                onBack = onBack,
                title = { T("生命周期钩子", Type.Title, FontWeight.Bold) },
                subtitle = cmd.title.ifBlank { null },
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                slots.forEach { slot ->
                    val group = groupFor(cmd.hooks, slot)
                    HookGroupCard(
                        title = slot.title,
                        description = slot.description,
                        group = group,
                        onAdd = { pickingSlot = slot },
                        onEdit = { item -> editHookAction(slot, item) },
                        onToggle = { itemId ->
                            updateSlot(slot) { g ->
                                g.copy(actions = g.actions.map { if (it.id == itemId) it.copy(enabled = !it.enabled) else it })
                            }
                        },
                        onRemove = { itemId ->
                            updateSlot(slot) { g -> g.copy(actions = g.actions.filterNot { it.id == itemId }) }
                        },
                        onActionMode = { mode ->
                            updateSlot(slot) { g -> g.copy(actionMode = mode) }
                        },
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        val activeSlot = pickingSlot
        if (activeSlot != null) {
            ComponentPickerPage(
                title = "添加「${activeSlot.title}」动作",
                section = CommandSection.ACTIONS,
                onBack = { pickingSlot = null },
                onLocked = { required ->
                    pickingSlot = null
                    val page = when {
                        com.flowglass.engine.ExecutionLayer.XPOSED in required -> SettingsPage.LSPosed
                        com.flowglass.engine.ExecutionLayer.ROOT in required -> SettingsPage.Root
                        else -> SettingsPage.Layers
                    }
                    onAuthorization(page)
                },
                onPick = { option ->
                    pickingSlot = null
                    addHookOption(activeSlot, option)
                },
            )
        }
    }
}

@Composable
private fun HookGroupCard(
    title: String,
    description: String,
    group: HookGroupConfig,
    onAdd: () -> Unit,
    onEdit: (CommandItem) -> Unit,
    onToggle: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    onActionMode: (ActionExecutionMode) -> Unit,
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
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T(title, Type.Title, FontWeight.Bold)
                T(description, Type.Caption, color = C.Muted)
            }
            Spacer(Modifier.width(8.dp))
            EditorAddButton("添加", "添加${title}动作", action = onAdd)
        }

        if (group.actions.isEmpty()) {
            T("未配置动作", Type.BodySm, color = C.Muted)
        } else {
            group.actions.forEachIndexed { idx, item ->
                if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                val summary = ActionSummary.parameterText(item).ifBlank { if (item.enabled) "点击配置参数" else "已停用" }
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
            if (group.actions.size > 1) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                val isParallel = group.actionMode == ActionExecutionMode.PARALLEL
                if (AppStyle.current == UiStyle.MIUIX) {
                    val items = remember {
                        listOf(
                            DropdownItem(text = "串行执行", summary = "按顺序逐条执行本组钩子动作"),
                            DropdownItem(text = "并行执行", summary = "同时并发执行本组钩子动作"),
                        )
                    }
                    WindowSpinnerPreference(
                        items = items,
                        selectedIndex = if (isParallel) 1 else 0,
                        title = "组内执行方式",
                        summary = if (isParallel) "同时并发执行本组钩子动作" else "按顺序逐条执行本组钩子动作",
                        insideMargin = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                        onSelectedIndexChange = { idx ->
                            onActionMode(if (idx == 1) ActionExecutionMode.PARALLEL else ActionExecutionMode.SERIAL)
                        },
                    )
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        T("组内动作并行执行", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar, modifier = Modifier.weight(1f))
                        val backdrop = LocalGlassBackdrop.current ?: com.kyant.backdrop.backdrops.rememberLayerBackdrop()
                        LiquidToggle(
                            selected = { isParallel },
                            onSelect = { on ->
                                onActionMode(if (on) ActionExecutionMode.PARALLEL else ActionExecutionMode.SERIAL)
                            },
                            backdrop = backdrop,
                        )
                    }
                }
            }
        }
    }
}
