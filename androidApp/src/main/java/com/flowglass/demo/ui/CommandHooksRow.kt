package com.flowglass.demo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidToggle
import top.yukonga.miuix.kmp.basic.BasicComponent

/**
 * Shared list row for hook/quit actions: row tap edits, trailing controls toggle enabled and
 * delete (neutral TrashMin). Keeps the left click area separate from the toggle so neither
 * swallows the other's gesture.
 */
@Composable
internal fun SimpleHookActionRow(
    item: CommandItem,
    summary: String,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
) {
    val title = if (item.enabled) item.name else "${item.name}（已停用）"
    if (AppStyle.current.usesMiuixControls) {
        BasicComponent(
            modifier = Modifier.fillMaxWidth(),
            title = title,
            summary = summary,
            insideMargin = PaddingValues(horizontal = 2.dp, vertical = 8.dp),
            onClick = onEdit,
            endActions = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RowEnableToggle(item.enabled, "启用${item.name}", onChange = { onToggle() })
                    DeleteItemButton(label = "删除${item.name}", onClick = onRemove)
                }
            },
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).editorAction("编辑${item.name}参数") { onEdit() }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T(title, Type.BodySm, FontWeight.SemiBold, color = if (item.enabled) C.OnSurface else C.Muted)
                T(summary, Type.Caption, color = C.Muted, maxLines = 2)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowEnableToggle(item.enabled, "启用${item.name}", onChange = { onToggle() })
            DeleteItemButton(label = "删除${item.name}", onClick = onRemove)
        }
    }
}

@Composable
internal fun RowEnableToggle(
    checked: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    val backdrop = LocalGlassBackdrop.current ?: com.kyant.backdrop.backdrops.rememberLayerBackdrop()
    LiquidToggle(
        selected = { checked },
        onSelect = onChange,
        backdrop = backdrop,
        modifier = modifier,
        label = label,
    )
}
