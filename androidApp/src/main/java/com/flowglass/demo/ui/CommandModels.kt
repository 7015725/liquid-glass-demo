package com.flowglass.demo.ui

import androidx.compose.ui.geometry.Offset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One command. Auto commands have triggers + conditions + actions;
 * one-tap commands only have actions and are fired manually.
 */
data class QuitConfig(
    val enabled: Boolean = false,
    val policy: com.flowglass.engine.QuitPolicy = com.flowglass.engine.QuitPolicy.ONLY_WHEN_RUNNING,
    val triggers: List<CommandItem> = emptyList(),
    val conditionMatch: com.flowglass.engine.MatchSpec =
        com.flowglass.engine.MatchSpec(mode = com.flowglass.engine.MatchMode.ALL),
    val conditions: List<CommandItem> = emptyList(),
    val actions: List<CommandItem> = emptyList(),
    val actionMode: com.flowglass.engine.ActionExecutionMode = com.flowglass.engine.ActionExecutionMode.SERIAL,
) {
    val isDefault: Boolean
        get() = !enabled && triggers.isEmpty() && conditions.isEmpty() && actions.isEmpty()

    fun allItems(): List<CommandItem> =
        (triggers + conditions + actions).allItems()
}

data class HookGroupConfig(
    val actions: List<CommandItem> = emptyList(),
    val actionMode: com.flowglass.engine.ActionExecutionMode = com.flowglass.engine.ActionExecutionMode.SERIAL,
) {
    val isEmpty: Boolean get() = actions.isEmpty()
}

data class HooksConfig(
    val onEnabled: HookGroupConfig = HookGroupConfig(),
    val onDisabled: HookGroupConfig = HookGroupConfig(),
    val onDeleted: HookGroupConfig = HookGroupConfig(),
    val onUpdated: HookGroupConfig = HookGroupConfig(),
    val onStopped: HookGroupConfig = HookGroupConfig(),
    val onStart: HookGroupConfig = HookGroupConfig(),
) {
    val isEmpty: Boolean
        get() = onEnabled.isEmpty && onDisabled.isEmpty && onDeleted.isEmpty &&
            onUpdated.isEmpty && onStopped.isEmpty && onStart.isEmpty

    fun configuredGroupCount(auto: Boolean): Int = if (auto) {
        listOf(onEnabled, onDisabled, onDeleted, onUpdated, onStopped).count { !it.isEmpty }
    } else {
        listOf(onStart, onStopped).count { !it.isEmpty }
    }

    fun allItems(): List<CommandItem> =
        (onEnabled.actions + onDisabled.actions + onDeleted.actions +
            onUpdated.actions + onStopped.actions + onStart.actions).allItems()
}

data class Cmd(
    val id: Long,
    val auto: Boolean,
    val ic: Ic,
    val title: String,
    val desc: String,
    val triggers: List<CommandItem> = emptyList(),
    val conditions: List<CommandItem> = emptyList(),
    val actions: List<CommandItem>,
    val category: Int = 0,
    val enabled: Boolean = true,
    val pinned: Boolean = false,
    val lastRun: String = "从未",
    val descriptionEdited: Boolean = true,
    /** TriggerMatch: ANY keeps the old behavior; ALL requires every trigger. */
    val triggerMatch: com.flowglass.engine.MatchSpec =
        com.flowglass.engine.MatchSpec(mode = com.flowglass.engine.MatchMode.ANY),
    /** ConditionMatch: ALL keeps the historical behavior; ANY/NONE combine the condition list. */
    val conditionMatch: com.flowglass.engine.MatchSpec =
        com.flowglass.engine.MatchSpec(mode = com.flowglass.engine.MatchMode.ALL),
    val runMode: com.flowglass.engine.RunMode = com.flowglass.engine.RunMode.DROP,
    /** auto | app | system; see SystemActionWhitelist. */
    val executionSide: String = "auto",
    /** UI-only user category, independent from the legacy integer bucket. */
    val userCategoryId: String? = null,
    /** Library icon id ("tabler:rocket"); null keeps the hand-drawn [ic]. */
    val iconId: String? = null,
    val actionMode: com.flowglass.engine.ActionExecutionMode = com.flowglass.engine.ActionExecutionMode.SERIAL,
    val ruleConcurrency: com.flowglass.engine.RuleConcurrency = com.flowglass.engine.RuleConcurrency.ASYNC,
    val quit: QuitConfig = QuitConfig(),
    val hooks: HooksConfig = HooksConfig(),
) {
    /** One persisted icon string: legacy enum name or "set:name". */
    val iconString: String get() = iconId ?: ic.name

    val meta: String
        get() = if (auto) "触发器 ${triggers.size} · 条件 ${conditions.size} · 任务 ${actions.allItems().size}"
        else "任务 ${actions.allItems().size} 项"
}

/**
 * Auto summaries are gone: only text the user typed is kept. Commands saved before this change
 * may still carry a generated description with descriptionEdited=false; clear it on load.
 */
internal fun Cmd.withClearedGeneratedDescription(): Cmd =
    if (descriptionEdited) this else copy(desc = "")

/** A brand-new command with no trigger and no action is a draft, not a list entry. */
internal fun Cmd.hasNoContent(): Boolean =
    if (auto) triggers.isEmpty() && actions.allItems().isEmpty()
    else actions.allItems().isEmpty()

/** Default-named blank drafts left behind by older builds are removed when the list loads. */
internal fun Cmd.isBlankDefaultDraft(): Boolean =
    hasNoContent() && title == if (auto) "未命名指令" else "未命名一键指令"

data class RunLog(
    val id: Long,
    val title: String,
    val reason: String,
    val time: String,
    val ok: Boolean,
    val ic: Ic,
    val detail: String = "",
    val steps: List<com.flowglass.demo.system.exec.StepResult> = emptyList(),
    val skipped: Boolean = false,
    val at: Long = 0,
    val durationMs: Long = 0,
    /** Library icon id when the command used one; see [Cmd.iconId]. */
    val iconId: String? = null,
) {
    val iconString: String get() = iconId ?: ic.name
}

data class MenuReq(val cmdId: Long, val auto: Boolean, val anchor: Offset)

data class UndoInfo(
    val cmd: Cmd,
    val index: Int,
    val label: String = cmd.title,
    /** Restores the whole command snapshot instead of reinserting a deleted command. */
    val restoreCommand: Boolean = false,
    /** Optional undo-bar text; delete keeps the existing wording. */
    val message: String? = null,
    /**
     * Local inverse of one delete or move, applied to the live command. Undo must not restore the
     * snapshot taken before the action, or edits made while the bar is visible are lost.
     */
    val patch: ((Cmd) -> Cmd)? = null,
    /** Canonical rule removed together with a deleted command, so undo can restore it. */
    val engineRule: com.flowglass.engine.Rule? = null,
    val presentation: com.flowglass.engine.RulePresentation? = null,
)

/** Where one node lived, so a delete or move can be reversed in the current tree. */
internal data class NodeSlot(val parentId: Long?, val branch: Int?, val index: Int)

internal fun List<CommandItem>.locateStep(id: Long, parentId: Long? = null, branch: Int? = null): NodeSlot? {
    forEachIndexed { index, item ->
        if (item.id == id) return NodeSlot(parentId, branch, index)
        item.children.locateStep(id, item.id, null)?.let { return it }
        item.branches.forEachIndexed { bi, b -> b.children.locateStep(id, item.id, bi)?.let { found -> return found } }
    }
    return null
}

internal fun List<CommandItem>.locateCondition(id: Long, parentId: Long? = null): NodeSlot? {
    forEach { item ->
        item.conditions.forEachIndexed { ci, child -> if (child.id == id) return NodeSlot(item.id, null, ci) }
        item.branches.forEachIndexed { bi, b ->
            b.conditions.forEachIndexed { ci, child -> if (child.id == id) return NodeSlot(item.id, bi, ci) }
        }
        item.children.locateCondition(id, item.id)?.let { return it }
        item.branches.forEachIndexed { bi, b -> b.children.locateCondition(id, item.id)?.let { found -> return found } }
    }
    return null
}

internal fun insertStep(items: List<CommandItem>, slot: NodeSlot, node: CommandItem): List<CommandItem> {
    if (slot.parentId == null) {
        if (slot.branch != null) return items
        return items.toMutableList().apply { add(slot.index.coerceIn(0, size), node) }
    }
    return items.updateItem(slot.parentId) { parent ->
        if (slot.branch == null) {
            parent.copy(children = parent.children.toMutableList().apply { add(slot.index.coerceIn(0, size), node) })
        } else {
            parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                if (index != slot.branch) branch
                else branch.copy(children = branch.children.toMutableList().apply { add(slot.index.coerceIn(0, size), node) })
            })
        }
    }
}

internal fun insertCondition(items: List<CommandItem>, slot: NodeSlot, node: CommandItem): List<CommandItem> =
    items.updateItem(slot.parentId ?: return items) { parent ->
        if (slot.branch == null) {
            parent.copy(conditions = parent.conditions.toMutableList().apply { add(slot.index.coerceIn(0, size), node) })
        } else {
            parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                if (index != slot.branch) branch
                else branch.copy(conditions = branch.conditions.toMutableList().apply { add(slot.index.coerceIn(0, size), node) })
            })
        }
    }

internal fun Cmd.withItems(section: CommandSection, items: List<CommandItem>): Cmd = when (section) {
    CommandSection.TRIGGERS -> copy(triggers = items)
    CommandSection.CONDITIONS -> copy(conditions = items)
    CommandSection.ACTIONS -> copy(actions = items)
}

private var nextId = 1000L

@Synchronized
fun newId(): Long {
    check(nextId < Long.MAX_VALUE) { "标识已用尽" }
    return nextId++
}

@Synchronized
internal fun reserveIds(saved: PersistedAppState) {
    val maximum = ((saved.autoCmds + saved.oneTaps).flatMap { cmd ->
        listOf(cmd.id) + (cmd.triggers + cmd.conditions).allItems().map { it.id } +
            cmd.actions.allItems().map { it.id }
    } + saved.logs.map { it.id } + saved.logs.flatMap { log -> log.steps.map { it.itemId } }).maxOrNull() ?: 0L
    require(maximum < Long.MAX_VALUE) { "存储标识超出范围" }
    nextId = maxOf(nextId, maximum + 1)
}

internal fun now(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
internal fun nowEpochMs(): Long = System.currentTimeMillis()

/** 全部 / 已开启 plus every trigger category the component registry declares. */
val AutoBaseFilters = listOf("全部", "已开启")
fun autoFilters(): List<String> = AutoBaseFilters + CommandCatalog.categories(CommandSection.TRIGGERS)

/** Category of a rule, read from its first trigger's metadata; falls back to the saved bucket. */
internal fun Cmd.categoryName(): String? =
    triggers.firstOrNull()?.typeId
        ?.let { CommandCatalog.meta(it)?.category }
        ?: CommandCatalog.legacyCategoryName(category)

/** Per-open editor state; only the CommandItem can reach the saved document on commit. */
internal data class ComponentEditSession(
    val draft: ComponentDraft,
    val rawParameters: MultiParameterDraft = MultiParameterDraft(),
    val authorizationPage: Int? = null,
)
