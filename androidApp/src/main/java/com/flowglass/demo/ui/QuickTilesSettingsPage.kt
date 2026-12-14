package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.trigger.QuickTileSlotConfig
import com.flowglass.demo.system.trigger.QuickTileSlots
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference

/**
 * Configures the 3 Quick Settings tile slots so users can bind them directly to one-tap
 * or auto commands and optionally reflect a boolean global variable as active/inactive state.
 */
@Composable
internal fun QuickTilesPage(state: AppState) {
    val ctx = LocalContext.current
    var rev by remember { mutableIntStateOf(0) }
    val configs = remember(rev) { QuickTileSlots.readAll(ctx) }
    val allCommands = remember(state.oneTaps.toList(), state.autoCmds.toList()) {
        state.oneTaps + state.autoCmds
    }
    val globalVarNames = remember(state.engineGlobals.keys.toList()) {
        state.engineGlobals.keys.sorted()
    }

    configs.forEachIndexed { idx, config ->
        GroupTitle("磁贴槽位 ${config.slot}", idx * 2)
        GroupCard(idx * 2 + 1) {
            QuickTileSlotCardBody(
                config = config,
                commands = allCommands,
                globalVarNames = globalVarNames,
                onSave = { updated ->
                    QuickTileSlots.write(ctx, updated)
                    rev += 1
                },
            )
        }
    }

    NoteCard(
        index = configs.size * 2,
        text = "在系统下拉控制中心编辑面板中添加「流光」「流光 2」「流光 3」磁贴，即可随时一键触发绑定指令。未绑定指令时，点击磁贴会发出「快捷设置磁贴」触发事件。",
    )
}

@Composable
private fun QuickTileSlotCardBody(
    config: QuickTileSlotConfig,
    commands: List<Cmd>,
    globalVarNames: List<String>,
    onSave: (QuickTileSlotConfig) -> Unit,
) {
    val commandOptions = remember(commands) {
        listOf(0L to "默认事件") + commands.map { cmd ->
            val prefix = if (cmd.auto) "[自动] " else "[一键] "
            cmd.id to "$prefix${cmd.title}"
        }
    }
    val selectedCmdIdx = remember(config.cmdId, commandOptions) {
        commandOptions.indexOfFirst { it.first == config.cmdId }.coerceAtLeast(0)
    }

    val varOptions = remember(globalVarNames) {
        listOf("" to "不绑定") + globalVarNames.map { it to it }
    }
    val selectedVarIdx = remember(config.stateVar, varOptions) {
        varOptions.indexOfFirst { it.first == config.stateVar }.coerceAtLeast(0)
    }

    var labelDraft by remember(config.slot, config.label) { mutableStateOf(config.label) }
    val defaultName = QuickTileSlots.defaultLabel(config.slot)

    if (AppStyle.current == UiStyle.MIUIX) {
        WindowDropdownPreference(
            title = "绑定指令",
            summary = if (config.cmdId == 0L) "未绑定时发送「快捷设置磁贴」触发事件" else "点击控制中心磁贴时直接执行",
            items = commandOptions.map { it.second },
            selectedIndex = selectedCmdIdx,
            onSelectedIndexChange = { index ->
                val chosenId = commandOptions.getOrNull(index)?.first ?: 0L
                onSave(config.copy(cmdId = chosenId))
            },
        )
        WindowDropdownPreference(
            title = "高亮状态变量",
            summary = "全局变量为 true 时磁贴高亮",
            items = varOptions.map { it.second },
            selectedIndex = selectedVarIdx,
            onSelectedIndexChange = { index ->
                val chosenVar = varOptions.getOrNull(index)?.first ?: ""
                onSave(config.copy(stateVar = chosenVar))
            },
        )
        BasicComponent(
            title = "磁贴名称",
            summary = "留空显示指令名或「$defaultName」",
            bottomAction = {
                TileLabelRow(
                    value = labelDraft,
                    placeholder = defaultName,
                    dirty = labelDraft.trim() != config.label,
                    onValueChange = { labelDraft = it },
                    onApply = { onSave(config.copy(label = labelDraft.trim())) },
                )
            },
        )
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GlassCycleRow(
                title = "绑定指令",
                value = commandOptions[selectedCmdIdx].second,
                onCycle = {
                    val next = (selectedCmdIdx + 1) % commandOptions.size
                    onSave(config.copy(cmdId = commandOptions[next].first))
                },
            )
            GlassCycleRow(
                title = "高亮状态变量",
                value = if (config.stateVar.isBlank()) "不绑定" else config.stateVar,
                onCycle = {
                    val next = (selectedVarIdx + 1) % varOptions.size
                    onSave(config.copy(stateVar = varOptions[next].first))
                },
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                T("磁贴名称", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
                TileLabelRow(
                    value = labelDraft,
                    placeholder = defaultName,
                    dirty = labelDraft.trim() != config.label,
                    onValueChange = { labelDraft = it },
                    onApply = { onSave(config.copy(label = labelDraft.trim())) },
                )
            }
        }
    }
}

@Composable
private fun GlassCycleRow(
    title: String,
    value: String,
    onCycle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedRectangle(Corners.Md))
            .background(C.Tonal)
            .pressable(0.98f) { onCycle() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(title, Type.Label, FontWeight.SemiBold, C.OnSurface)
            Spacer(Modifier.height(2.dp))
            T(value, Type.Caption, color = C.OnSurfaceVar, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        LineIcon(Ic.UpDown, C.Muted, 16.dp)
    }
}

@Composable
private fun TileLabelRow(
    value: String,
    placeholder: String,
    dirty: Boolean,
    onValueChange: (String) -> Unit,
    onApply: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val fieldShape = RoundedRectangle(Corners.Md)
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(fieldShape)
                .background(C.Field)
                .border(1.dp, C.Divider, fieldShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                T(placeholder, Type.BodySm, color = C.Muted)
            }
            BasicTextField(
                value = value,
                onValueChange = { if (it.length <= 18) onValueChange(it) },
                singleLine = true,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                cursorBrush = SolidColor(C.Primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (dirty) {
            Box(
                modifier = Modifier
                    .clip(Capsule())
                    .background(C.Primary)
                    .pressable { onApply() }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                T("保存", Type.Label, FontWeight.SemiBold, C.OnPrimary)
            }
        }
    }
}
