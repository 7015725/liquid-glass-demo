package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

/** One valid destination in the "移动到…" tree. */
internal data class MoveTarget(
    val parentId: Long?,
    val branch: Int?,
    val label: String,
    val path: String,
    val detail: String,
    val depth: Int,
    val isCurrent: Boolean = false,
    val steps: List<CommandItem> = emptyList(),
)

/** Builds the destination tree without exposing the source or any of its descendants. */
internal fun moveTargets(actions: List<CommandItem>, sourceId: Long): List<MoveTarget> =
    moveTargets(actions, setOf(sourceId))

/** Builds the destination tree without exposing any moving source or its descendants. */
internal fun moveTargets(actions: List<CommandItem>, sourceIds: Set<Long>): List<MoveTarget> {
    val currentSlots = sourceIds.mapNotNull { actions.locateStep(it) }
    val singleContainer = currentSlots
        .map { it.parentId to it.branch }
        .distinct()
        .singleOrNull()
    val out = mutableListOf<MoveTarget>()
    out += MoveTarget(
        parentId = null,
        branch = null,
        label = "根层",
        path = "根层",
        detail = "${actions.size} 个步骤",
        depth = 0,
        isCurrent = singleContainer == (null to null),
        steps = actions.filterNot { it.id in sourceIds },
    )
    fun walk(items: List<CommandItem>, path: List<String>, depth: Int) {
        for (item in items) {
            if (item.id in sourceIds) continue
            if (!item.canHostSteps()) continue
            val nextPath = path + item.name
            val bodyDetail = when {
                item.children.isEmpty() -> "空块 · 放到第一个步骤"
                item.collapsed -> "已折叠 · ${item.children.size} 步"
                else -> "${item.children.size} 步"
            }
            out += MoveTarget(
                parentId = item.id,
                branch = null,
                label = item.name,
                path = nextPath.joinToString(" › "),
                detail = "块主体 · $bodyDetail",
                depth = depth,
                isCurrent = singleContainer == (item.id to null),
                steps = item.children.filterNot { it.id in sourceIds },
            )
            item.branches.forEachIndexed { index, branch ->
                if (item.typeId != "block.switch" && branch.conditions.isNotEmpty()) return@forEachIndexed
                val branchLabel = if (item.typeId == "block.switch") {
                    branch.caseValue.trim().ifBlank { "默认分支" }
                } else {
                    "否则"
                }
                val branchPath = nextPath + branchLabel
                val branchDetail = when {
                    branch.children.isEmpty() -> "空分支 · 放到第一个步骤"
                    item.collapsed -> "已折叠 · ${branch.children.size} 步"
                    else -> "${branch.children.size} 步"
                }
                out += MoveTarget(
                    parentId = item.id,
                    branch = index,
                    label = branchLabel,
                    path = branchPath.joinToString(" › "),
                    detail = "分支 · $branchDetail",
                    depth = depth + 1,
                    isCurrent = singleContainer == (item.id to index),
                    steps = branch.children.filterNot { it.id in sourceIds },
                )
            }
            walk(item.children, nextPath, depth + 1)
            item.branches.forEachIndexed { _, branch ->
                if (item.typeId != "block.switch" && branch.conditions.isNotEmpty()) return@forEachIndexed
                val branchLabel = if (item.typeId == "block.switch") {
                    branch.caseValue.trim().ifBlank { "默认分支" }
                } else {
                    "否则"
                }
                walk(branch.children, nextPath + branchLabel, depth + 2)
            }
        }
    }
    walk(actions, listOf("根层"), 1)
    return out
}

@Composable
internal fun MoveToPanel(
    state: AppState,
    cmd: Cmd,
    sourceId: Long,
    onDone: () -> Unit,
) {
    MoveToPanel(state, cmd, listOf(sourceId), onDone)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoveToPanel(
    state: AppState,
    cmd: Cmd,
    sourceIds: List<Long>,
    onDone: () -> Unit,
) {
    val sources = sourceIds.mapNotNull { cmd.actions.findActionNode(it) }
    if (sources.isEmpty()) return
    val idSet = remember(sourceIds) { sourceIds.toSet() }
    val targets = remember(cmd.actions, idSet) { moveTargets(cmd.actions, idSet) }
    var expandedKey by remember(idSet) { mutableStateOf<Pair<Long?, Int?>?>(null) }
    val sourceLabel = if (sources.size == 1) "「${sources.single().name}」" else "已选的 ${sources.size} 个步骤"

    Column(Modifier.fillMaxWidth().background(C.Bg)) {
        T("把${sourceLabel}放到…", Type.BodySm, color = C.OnSurfaceVar, modifier = Modifier.fillMaxWidth())
        T(
            "可直接放到开头、末尾，或展开插到指定步骤之后。",
            Type.Caption,
            color = C.Muted,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(2.dp))
    targets.forEach { target ->
        val key = target.parentId to target.branch
        val expanded = expandedKey == key
        val shape = RoundedRectangle(Corners.Card)
        Column(
            Modifier.fillMaxWidth()
                .padding(start = (target.depth.coerceAtMost(3) * 12).dp)
                .clip(shape)
                .background(C.Card)
                .then(if (target.isCurrent) Modifier.border(1.dp, C.Primary, shape) else Modifier)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                T(target.label, Type.Body, FontWeight.SemiBold, C.OnSurface, maxLines = 1)
                if (target.isCurrent) {
                    Box(
                        Modifier.clip(Capsule()).background(C.PrimarySoft)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        T("当前位置", Type.Caption, FontWeight.SemiBold, C.Primary, maxLines = 1)
                    }
                }
                T(target.detail, Type.Caption, color = C.Muted, maxLines = 1, modifier = Modifier.weight(1f))
            }
            T(target.path, Type.Caption, color = C.Muted, maxLines = 1)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EditorPill("放到开头", "把${sourceLabel}放到${target.path}开头") {
                    commitMove(state, cmd, sourceIds, target, targetIndex = 0, onDone = onDone)
                }
                EditorPill("放到末尾", "把${sourceLabel}放到${target.path}末尾") {
                    commitMove(state, cmd, sourceIds, target, targetIndex = target.steps.size, onDone = onDone)
                }
                if (target.steps.isNotEmpty()) {
                    EditorPill(
                        if (expanded) "收起步骤" else "插到某步后",
                        "在${target.path}中选择要插入其后的步骤",
                        Modifier.testTag("move-after-toggle-${target.parentId ?: "root"}-${target.branch ?: "body"}"),
                    ) {
                        expandedKey = if (expanded) null else key
                    }
                }
            }
            if (expanded && target.steps.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    target.steps.forEachIndexed { idx, step ->
                        Row(
                            Modifier.fillMaxWidth()
                                .testTag("move-after-step-${step.id}")
                                .clip(RoundedRectangle(Corners.Md))
                                .background(C.Tonal)
                                .editorAction("插到第${idx + 1}步「${step.name}」之后") {
                                    commitMove(state, cmd, sourceIds, target, targetIndex = idx + 1, onDone = onDone)
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            T("${idx + 1}.", Type.Caption, FontWeight.SemiBold, C.Muted)
                            Spacer(Modifier.width(6.dp))
                            LineIcon(step.ic, if (step.enabled) C.OnSurfaceVar else C.Muted, 16.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                T(step.name, Type.BodySm, FontWeight.Medium, C.OnSurface, maxLines = 1)
                                if (step.note.isNotBlank()) {
                                    T(step.note, Type.Caption, color = C.Muted, maxLines = 1)
                                }
                            }
                            T("插到此处后", Type.Caption, FontWeight.SemiBold, C.Primary, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

private fun commitMove(
    state: AppState,
    cmd: Cmd,
    sourceIds: List<Long>,
    target: MoveTarget,
    targetIndex: Int,
    onDone: () -> Unit,
) {
    if (sourceIds.size == 1) {
        state.moveActionTo(cmd.id, sourceIds.single(), target.parentId, target.branch, targetIndex)
    } else {
        state.moveActionsTo(cmd.id, sourceIds, target.parentId, target.branch, targetIndex)
    }
    onDone()
}
