package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.engine.BuiltInComponents
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

private sealed interface OutlineRow {
    val depth: Int

    data class BranchHeader(
        val ownerId: Long,
        val branchIndex: Int,
        val label: String,
        val count: Int,
        override val depth: Int,
    ) : OutlineRow

    data class StepNode(
        val item: CommandItem,
        val number: String,
        val parentBlockId: Long?,
        val isBlock: Boolean,
        override val depth: Int,
    ) : OutlineRow
}

private fun buildOutlineRows(actions: List<CommandItem>): List<OutlineRow> {
    val out = mutableListOf<OutlineRow>()
    val registry = BuiltInComponents.registry()
    fun walk(items: List<CommandItem>, prefix: String, parentBlockId: Long?, depth: Int) {
        items.forEachIndexed { index, item ->
            val number = if (prefix.isEmpty()) "${index + 1}" else "$prefix.${index + 1}"
            val block = item.typeId?.let { registry.find(it)?.block }
            val isBlock = block in EditorBlockNavigator.BlockPageKinds
            out += OutlineRow.StepNode(
                item = item,
                number = number,
                parentBlockId = parentBlockId,
                isBlock = isBlock,
                depth = depth,
            )
            if (isBlock) {
                walk(item.children, number, item.id, depth + 1)
                item.branches.forEachIndexed { bIndex, branch ->
                    if (item.typeId != "block.switch" && branch.conditions.isNotEmpty()) return@forEachIndexed
                    val label = if (item.typeId == "block.switch") {
                        branch.caseValue.trim().ifBlank { "默认分支" }
                    } else {
                        "否则"
                    }
                    out += OutlineRow.BranchHeader(
                        ownerId = item.id,
                        branchIndex = bIndex,
                        label = label,
                        count = branch.children.size,
                        depth = depth + 1,
                    )
                    walk(branch.children, "$number.$label", item.id, depth + 2)
                }
            }
        }
    }
    walk(actions, prefix = "", parentBlockId = null, depth = 0)
    return out
}

/**
 * Global tree outline of all action steps and nested flow blocks inside a command.
 * Lets the user orient across deep BlockPages and jump directly to any block or owning page.
 */
@Composable
internal fun FlowOutlinePanel(
    state: AppState,
    cmd: Cmd,
    currentBlockId: Long?,
    onJumpToRoot: () -> Unit,
    onJumpToBlock: (Long) -> Unit,
    onJumpToStep: (parentBlockId: Long?, stepId: Long) -> Unit,
) {
    val rows = remember(cmd.actions) { buildOutlineRows(cmd.actions) }
    val issueOwners = remember(cmd) {
        state.validationItems(cmd).mapNotNull { it.ownerId }.toSet()
    }
    val lastSteps = state.lastRunSteps[cmd.id].orEmpty()
    val totalSteps = remember(rows) { rows.count { it is OutlineRow.StepNode } }

    Column(
        Modifier.fillMaxWidth().testTag("flow-outline-panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(
            "共 $totalSteps 个步骤 · 点击流程块或步骤直接跳转",
            Type.Caption,
            color = C.Muted,
        )
        val rootShape = RoundedRectangle(Corners.Card)
        Row(
            Modifier.fillMaxWidth()
                .testTag("outline-root")
                .clip(rootShape)
                .background(C.Card)
                .then(if (currentBlockId == null) Modifier.border(1.dp, C.Primary, rootShape) else Modifier)
                .editorAction("跳转到根层") { onJumpToRoot() }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(26.dp).clip(Capsule()).background(C.Tonal),
                contentAlignment = Alignment.Center,
            ) {
                LineIcon(Ic.List, C.OnSurfaceVar, 16.dp)
            }
            Spacer(Modifier.width(8.dp))
            T(
                cmd.title.ifBlank { "未命名指令" },
                Type.BodySm,
                FontWeight.SemiBold,
                C.OnSurface,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (currentBlockId == null) {
                OutlinePill("当前页", C.PrimarySoft, C.Primary)
            } else {
                T("根层", Type.Caption, color = C.Muted)
            }
        }

        if (rows.isEmpty()) {
            T("尚未添加任务步骤", Type.BodySm, color = C.Muted, modifier = Modifier.padding(vertical = 8.dp))
            return
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEach { row ->
                val indent = (row.depth.coerceAtMost(4) * 14).dp
                when (row) {
                    is OutlineRow.BranchHeader -> {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = indent)
                                .clip(RoundedRectangle(Corners.Md))
                                .background(C.Tonal)
                                .editorAction("跳转到${row.label}分支") { onJumpToBlock(row.ownerId) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            T(
                                "↳ ${row.label}",
                                Type.Caption,
                                FontWeight.SemiBold,
                                C.OnSurfaceVar,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            T("${row.count} 步", Type.Caption, color = C.Muted, maxLines = 1)
                        }
                    }
                    is OutlineRow.StepNode -> {
                        val item = row.item
                        val isCurrent = row.isBlock && currentBlockId == item.id
                        val lastStep = lastSteps[item.id]
                        val hasIssue = item.id in issueOwners
                        val shape = RoundedRectangle(Corners.Md)
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = indent)
                                .testTag("outline-node-${item.id}")
                                .clip(shape)
                                .background(if (row.isBlock) C.Card else C.Tonal)
                                .then(if (isCurrent) Modifier.border(1.dp, C.Primary, shape) else Modifier)
                                .editorAction(
                                    if (row.isBlock) "打开流程块${item.name}" else "定位到步骤${item.name}",
                                ) {
                                    if (row.isBlock) onJumpToBlock(item.id)
                                    else onJumpToStep(row.parentBlockId, item.id)
                                }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            T(
                                row.number,
                                Type.Caption,
                                FontWeight.SemiBold,
                                C.Muted,
                                maxLines = 1,
                            )
                            Spacer(Modifier.width(8.dp))
                            LineIcon(item.ic, if (item.enabled) C.OnSurfaceVar else C.Muted, 16.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    T(
                                        item.name,
                                        Type.BodySm,
                                        if (row.isBlock) FontWeight.SemiBold else FontWeight.Medium,
                                        if (item.enabled) C.OnSurface else C.Muted,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (isCurrent) OutlinePill("当前页", C.PrimarySoft, C.Primary)
                                    if (!item.enabled) OutlinePill("已停用", C.Tonal, C.Muted)
                                    if (lastStep?.status == StepStatus.FAILURE) OutlinePill("失败", C.BadSoft, C.Bad)
                                    if (hasIssue) OutlinePill("待修复", C.BadSoft, C.Bad)
                                }
                                if (item.note.isNotBlank()) {
                                    T(item.note, Type.Caption, color = C.OnSurfaceVar, maxLines = 1)
                                }
                            }
                            if (row.isBlock) {
                                Spacer(Modifier.width(6.dp))
                                LineIcon(Ic.ChevronRight, C.Muted, 16.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OutlinePill(text: String, bg: androidx.compose.ui.graphics.Color, fg: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier.clip(Capsule()).background(bg).padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        T(text, Type.Caption, FontWeight.SemiBold, fg, maxLines = 1)
    }
}
