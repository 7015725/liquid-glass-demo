package com.flowglass.demo.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.JavaCodeGate
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.RunRuleParameter
import com.flowglass.engine.VariableName
import com.flowglass.engine.VariableScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.mozilla.javascript.CompilerEnvirons
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.Parser as RhinoParser
import org.mozilla.javascript.Token as RhinoToken
import org.mozilla.javascript.ast.FunctionCall
import org.mozilla.javascript.ast.Name
import org.mozilla.javascript.ast.NewExpression
import org.mozilla.javascript.ast.ObjectProperty
import org.mozilla.javascript.ast.PropertyGet
import org.mozilla.javascript.ast.RegExpLiteral
import org.mozilla.javascript.ast.StringLiteral
import org.mozilla.javascript.ast.WithStatement
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One command. Auto commands have triggers + conditions + actions;
 * one-tap commands only have actions and are fired manually.
 */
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
    val runMode: com.flowglass.engine.RunMode = com.flowglass.engine.RunMode.DROP,
    /** auto | app | system; see SystemActionWhitelist. */
    val executionSide: String = "auto",
    /** UI-only user category, independent from the legacy integer bucket. */
    val userCategoryId: String? = null,
) {
    val meta: String
        get() = if (auto) "触发器 ${triggers.size} · 条件 ${conditions.size} · 任务 ${actions.allItems().size}"
        else "任务 ${actions.allItems().size} 项"
}

/**
 * Auto summaries are gone: only text the user typed is kept. Commands saved before this change
 * may still carry a generated description with descriptionEdited=false; clear it on load.
 */
private fun Cmd.withClearedGeneratedDescription(): Cmd =
    if (descriptionEdited) this else copy(desc = "")

/** A brand-new command with no trigger and no action is a draft, not a list entry. */
private fun Cmd.hasNoContent(): Boolean =
    if (auto) triggers.isEmpty() && actions.allItems().isEmpty()
    else actions.allItems().isEmpty()

/** Default-named blank drafts left behind by older builds are removed when the list loads. */
private fun Cmd.isBlankDefaultDraft(): Boolean =
    hasNoContent() && title == if (auto) "未命名指令" else "未命名一键指令"

data class RunLog(val id: Long, val title: String, val reason: String, val time: String, val ok: Boolean, val ic: Ic,
    val detail: String = "", val steps: List<com.flowglass.demo.system.exec.StepResult> = emptyList(),
    val skipped: Boolean = false, val at: Long = 0, val durationMs: Long = 0)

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
private data class NodeSlot(val parentId: Long?, val branch: Int?, val index: Int)

private fun List<CommandItem>.locateStep(id: Long, parentId: Long? = null, branch: Int? = null): NodeSlot? {
    forEachIndexed { index, item ->
        if (item.id == id) return NodeSlot(parentId, branch, index)
        item.children.locateStep(id, item.id, null)?.let { return it }
        item.branches.forEachIndexed { bi, b -> b.children.locateStep(id, item.id, bi)?.let { found -> return found } }
    }
    return null
}

private fun List<CommandItem>.locateCondition(id: Long, parentId: Long? = null): NodeSlot? {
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

private fun insertStep(items: List<CommandItem>, slot: NodeSlot, node: CommandItem): List<CommandItem> {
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

private fun insertCondition(items: List<CommandItem>, slot: NodeSlot, node: CommandItem): List<CommandItem> =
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

private fun Cmd.withItems(section: CommandSection, items: List<CommandItem>): Cmd = when (section) {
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

private fun now(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
private fun nowEpochMs(): Long = System.currentTimeMillis()

/** 全部 / 已开启 plus every trigger category the component registry declares. */
val AutoBaseFilters = listOf("全部", "已开启")
fun autoFilters(): List<String> = AutoBaseFilters + CommandCatalog.categories(CommandSection.TRIGGERS)

/** Category of a rule, read from its first trigger's metadata; falls back to the saved bucket. */
internal fun Cmd.categoryName(): String? =
    triggers.firstOrNull()?.typeId
        ?.let { CommandCatalog.meta(it)?.category }
        ?: CommandCatalog.legacyCategoryName(category)

/** Per-open editor state; only the CommandItem can reach the saved document on commit. */
private data class ComponentEditSession(
    val draft: ComponentDraft,
    val rawParameters: MultiParameterDraft = MultiParameterDraft(),
    val authorizationPage: Int? = null,
)

@Stable
class AppState internal constructor(saved: PersistedAppState?) {
    constructor() : this(null)
    private var executionEngine: com.flowglass.demo.system.exec.ExecutionEngine? = null
    private var variableRenameContext: Context? = null
    fun bindExecutionContext(
        context: android.content.Context,
        traceSink: com.flowglass.engine.log.TraceSink? = null,
    ) {
        variableRenameContext = context.applicationContext
        val engine = com.flowglass.demo.system.exec.ExecutionRuntime.engine(context)
        if (traceSink != null) engine.traceSink = traceSink
        bindExecutionEngine(engine)
    }

    /** Persisted rule locals plus globals, keyed by name; the trigger host evaluates conditions before a run. */
    internal fun persistedVariablesFor(engineRuleId: String): Map<String, Any?> {
        val rule = engineRules.firstOrNull { it.id == engineRuleId } ?: return emptyMap()
        val globals = LinkedHashMap<String, Any?>()
        // Globals first: a same-named local shadows them, matching RunScopes.flattened().
        for ((name, json) in engineGlobals) {
            val type = com.flowglass.engine.VariableType.fromStorage(engineGlobalMeta[name]?.type) ?: continue
            // A value that does not match its declared type must not abort trigger dispatch for every rule.
            globals[name] = runCatching { com.flowglass.engine.VariableValues.fromJson(json, type) }.getOrNull() ?: continue
        }
        val locals = LinkedHashMap<String, Any?>()
        for (local in rule.locals) {
            val type = com.flowglass.engine.VariableType.fromStorage(local.type) ?: continue
            locals[local.name] = runCatching { com.flowglass.engine.VariableValues.fromJson(local.initial, type) }
                .getOrNull() ?: continue
        }
        // Same projection the rule body uses: bare names (local shadows global) plus explicit
        // `global.` / `rule.` aliases, so a top-level condition can use either spelling.
        return com.flowglass.engine.VariableScopes.persisted(globals, locals)
    }

    internal fun bindExecutionEngine(engine: com.flowglass.demo.system.exec.ExecutionEngine) {
        executionEngine = engine
        // Async run_rule starts a normal AppState run: its own log row, job, stop button and budget.
        engine.ruleLookup = { target ->
            (autoCmds + oneTaps).firstOrNull { it.title.trim() == target.trim() }
        }
        engine.globalsProvider = { engineGlobals to engineGlobalMeta }
        engine.ruleResolver = { cmdId ->
            val ruleId = engineUi.presentation.entries.firstOrNull { it.value.legacyId == cmdId }?.key
            engineRules.firstOrNull { it.id == ruleId }
        }
        engine.ruleLauncher = { target, reason, vars ->
            val cmd = (autoCmds + oneTaps).firstOrNull { it.title.trim() == target.trim() }
            if (cmd == null) com.flowglass.engine.ActionOutcome(
                com.flowglass.engine.StepStatus.FAILURE, "找不到指令：$target",
            ) else if (executing.containsKey(cmd.id)) com.flowglass.engine.ActionOutcome(
                com.flowglass.engine.StepStatus.FAILURE, "「$target」正在运行，已跳过本次调用",
            ) else {
                com.flowglass.demo.system.exec.ExecutionRuntime.scope.launch {
                    execute(cmd, com.flowglass.demo.system.exec.ExecutionRuntime.scope, reason, vars)
                }
                com.flowglass.engine.ActionOutcome(com.flowglass.engine.StepStatus.SUCCESS, "已发起「$target」")
            }
        }
        engine.documentEpoch = { documentEpoch }
        engine.variableWriter = { ruleId, ruleWrites, globalWrites, epoch ->
            com.flowglass.demo.system.exec.ExecutionRuntime.scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                if (epoch == documentEpoch) applyVariableWrites(ruleId, ruleWrites, globalWrites)
            }
        }
        engine.variableDefinitionWriter = { ruleId, locals, globals, epoch ->
            com.flowglass.demo.system.exec.ExecutionRuntime.scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                if (epoch == documentEpoch) applyVariableDefinitions(ruleId, locals, globals)
            }
        }
    }

    private fun applyVariableDefinitions(
        ruleId: String,
        locals: List<com.flowglass.engine.VariableDefinition>,
        globals: List<com.flowglass.engine.VariableDefinition>,
    ) {
        if (locals.isNotEmpty()) {
            engineRules = engineRules.map { rule ->
                if (rule.id != ruleId) rule else {
                    var definitions = rule.locals
                    val values = com.flowglass.engine.VariableValues
                    for (definition in locals) {
                        val index = definitions.indexOfFirst { it.name == definition.name }
                        val previous = definitions.getOrNull(index)
                        val initial = when {
                            previous == null -> values.toJson(definition.initial)
                            previous.type == definition.type.storageKey -> previous.initial
                            else -> try {
                                values.toJson(values.fromJson(previous.initial, definition.type))
                            } catch (_: IllegalArgumentException) {
                                // 旧初值不能转为新类型时，以引擎已校验的赋值作为新的重置初值。
                                values.toJson(definition.initial)
                            }
                        }
                        val next = com.flowglass.engine.LocalVariable(
                            name = definition.name,
                            type = definition.type.storageKey,
                            initial = initial,
                            resetEachRun = definition.resetEachRun,
                            note = previous?.note.orEmpty(),
                        )
                        definitions = if (index >= 0) definitions.toMutableList().also { it[index] = next }
                        else definitions + next
                    }
                    rule.copy(locals = definitions)
                }
            }
        }
        if (globals.isNotEmpty()) {
            engineGlobalMeta = engineGlobalMeta + globals.associate { definition ->
                definition.name to (engineGlobalMeta[definition.name]?.copy(
                    type = definition.type.storageKey,
                ) ?: com.flowglass.engine.GlobalVariableMeta(definition.type.storageKey))
            }
        }
    }

    private fun applyVariableWrites(ruleId: String, ruleWrites: Map<String, Any?>, globalWrites: Map<String, Any?>) {
        if (ruleWrites.isNotEmpty()) {
            engineRules = engineRules.map { rule ->
                if (rule.id != ruleId) rule else {
                    var locals = rule.locals
                    for ((name, value) in ruleWrites) {
                        val element = com.flowglass.engine.VariableValues.toJson(value)
                        val index = locals.indexOfFirst { it.name == name }
                        locals = if (index >= 0) locals.toMutableList().also {
                            it[index] = it[index].copy(initial = element)
                        } else locals + com.flowglass.engine.LocalVariable(
                            name = name, type = com.flowglass.engine.VariableValues.inferType(value).storageKey,
                            initial = element,
                        )
                    }
                    rule.copy(locals = locals)
                }
            }
        }
        if (globalWrites.isNotEmpty()) {
            engineGlobals = engineGlobals + globalWrites.mapValues {
                com.flowglass.engine.VariableValues.toJson(it.value)
            }
            engineGlobalMeta = engineGlobalMeta + globalWrites.keys.associateWith { name ->
                engineGlobalMeta[name] ?: com.flowglass.engine.GlobalVariableMeta()
            }
        }
    }

    var editing by mutableStateOf<Long?>(null)
    /** The single command created by the current editor session, if it is still a blank draft. */
    private var newCommandId: Long? = null
    /** 编辑页标题输入框的原始文本；null 表示显示已保存标题。空草稿不写回指令。 */
    var editorTitleDraft by mutableStateOf<String?>(null)
    /** 参数页打开中的指令 id；与 actionEditing 同时非空时显示该步骤的参数页。 */
    var actionEditingCmd by mutableStateOf<Long?>(null)
    /** 参数页正在编辑的步骤 id。 */
    var actionEditing by mutableStateOf<Long?>(null)
    private var componentEditSession by mutableStateOf<ComponentEditSession?>(null)
    /** Assigning a new draft opens a new session; ordinary edits retain its raw form state. */
    var componentDraft: ComponentDraft?
        get() = componentEditSession?.draft
        set(value) { componentEditSession = value?.let { ComponentEditSession(it) } }
    internal val componentRawParameters: MultiParameterDraft?
        get() = componentEditSession?.rawParameters
    /** The authorization detour belongs to the open (in-memory only) editor session. */
    internal var componentAuthorizationPage: Int?
        get() = componentEditSession?.authorizationPage
        set(value) { componentEditSession = componentEditSession?.copy(authorizationPage = value) }
    /** 指令编辑页里正在配置输出变量的动作 id；null 表示未打开。 */
    var outputItemId by mutableStateOf<Long?>(null)
    var storageError by mutableStateOf<String?>(null)
    /** 编辑页内的即时提示（例如未通过校验时拒绝启用）。 */
    var editorNotice by mutableStateOf<String?>(null)
    /** File-picker payloads outlive the Activity but must not enter the saved-state Bundle. */
    var pendingExportText by mutableStateOf<String?>(null)
    var pendingImportJson by mutableStateOf<String?>(null)
    var pendingShareJson by mutableStateOf<String?>(null)
    var sharingCmdId by mutableStateOf<Long?>(null)
    internal var engineRules by mutableStateOf(saved?.engineRules.orEmpty())
    internal var engineGlobals by mutableStateOf(saved?.engineGlobals.orEmpty())
    internal var engineGlobalMeta by mutableStateOf(saved?.engineGlobalMeta.orEmpty())
    internal var engineUi by mutableStateOf(saved?.engineUi ?: com.flowglass.engine.RuleUiMetadata())
    /** 当前块编辑页路径；空表示指令根页。 */
    var blockPath by mutableStateOf<List<Long>>(emptyList())

    fun openEditor(id: Long) {
        if (find(id) != null) {
            if (id != newCommandId) newCommandId = null
            editing = id
            editorTitleDraft = null
            blockPath = emptyList()
        }
    }

    /** True when [id] can be opened from the current page as a block page. */
    fun canOpenBlock(id: Long): Boolean {
        val cmd = editing?.let(::find) ?: return false
        val node = cmd.actions.findActionNode(id) ?: return false
        if (blockKind(node) !in BlockPageKinds) return false
        val parentId = blockPath.lastOrNull() ?: return cmd.actions.any { it.id == id }
        val parent = cmd.actions.findActionNode(parentId) ?: return false
        return (parent.children + parent.branches.flatMap { it.children }).any { it.id == id }
    }

    fun openBlock(id: Long) {
        if (canOpenBlock(id)) blockPath = blockPath + id
    }

    fun backBlock() { blockPath = blockPath.dropLast(1) }

    fun gotoBlock(index: Int) { blockPath = blockPath.take((index + 1).coerceAtLeast(0)) }

    /** Path from the command root to [blockId], or null when it is not an openable block. */
    fun blockPathTo(blockId: Long): List<Long>? {
        val cmd = editing?.let(::find) ?: return null
        fun walk(items: List<CommandItem>, ancestors: List<Long>): List<Long>? {
            for (item in items) {
                val isBlock = blockKind(item) in BlockPageKinds
                val next = if (isBlock) ancestors + item.id else ancestors
                if (isBlock && item.id == blockId) return next
                walk(item.children, next)?.let { return it }
                for (branch in item.branches) {
                    walk(branch.children, next)?.let { return it }
                }
            }
            return null
        }
        return walk(cmd.actions, emptyList())
    }

    /** Opens the page that owns [blockId], including a nested block from a validation row. */
    fun openBlockAt(blockId: Long) {
        val path = blockPathTo(blockId) ?: return
        blockPath = validBlockPath(path)
    }

    /** Drops any path level whose node is missing, wrong kind or no longer a direct child. */
    fun validBlockPath(path: List<Long>): List<Long> {
        val cmd = editing?.let(::find) ?: return emptyList()
        var items = cmd.actions
        val out = mutableListOf<Long>()
        for (id in path) {
            val node = items.firstOrNull { it.id == id } ?: break
            if (blockKind(node) !in BlockPageKinds) break
            out += id
            items = node.children + node.branches.flatMap { it.children }
        }
        return out
    }

    private fun blockKind(item: CommandItem): com.flowglass.engine.BlockKind? =
        item.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it)?.block }

    companion object {
        private val BlockPageKinds = setOf(
            com.flowglass.engine.BlockKind.IF,
            com.flowglass.engine.BlockKind.LOOP,
            com.flowglass.engine.BlockKind.WAIT,
        )
    }

    fun closeEditor() = closeEditor(discardEmptyDraft = true)

    private fun closeEditor(discardEmptyDraft: Boolean) {
        val id = editing
        val cmd = id?.let(::find)
        if (discardEmptyDraft && cmd != null && id == newCommandId && cmd.hasNoContent()) {
            listFor(cmd.auto).removeAll { it.id == cmd.id }
            ruleIdFor(cmd.id)?.let { ruleId ->
                engineRules = engineRules.filterNot { it.id == ruleId }
                engineUi = engineUi.copy(presentation = engineUi.presentation - ruleId)
            }
        } else if (id != null) {
            update(id) { cmd ->
                if (cmd.title.isBlank()) cmd.copy(title = availableTitle("", cmd.auto)) else cmd
            }
        }
        newCommandId = null
        editing = null
        editorTitleDraft = null
        blockPath = emptyList()
        actionEditing = null
        actionEditingCmd = null
        componentDraft = null
        outputItemId = null
    }
    /**
     * Title and call edge are committed together on every keystroke: autosave may persist the
     * title within 500 ms or on ON_STOP, so deferring `rewriteCallTargets` to closeEditor can
     * leave a dangling `run_rule` after a process death or a jump to another command.
     */
    fun setTitle(id: Long, text: String) {
        val current = find(id) ?: return
        // Keep the raw text even when it is blank: the field must be clearable while the user
        // types a replacement. Only a non-blank title is written back to the command.
        editorTitleDraft = text
        val title = text.trim()
        if (title.isEmpty()) return
        if (title == current.title) return
        if ((autoCmds + oneTaps).any { it.id != id && it.title.trim().equals(title, ignoreCase = true) }) {
            editorNotice = "已有同名指令「$title」，请换一个名称"
            return
        }
        update(id) { it.copy(title = title) }
        rewriteCallTargets(current.title.trim(), title)
    }

    fun clearTitleDraft() {
        editorTitleDraft = null
    }

    fun setDescription(id: Long, text: String) = update(id) { it.copy(desc = text, descriptionEdited = true) }
    fun setIcon(id: Long, ic: Ic) = update(id) { it.copy(ic = ic) }
    /** Appends a step inside a container (if then / loop body / branch body). */
    fun addChildItem(cmdId: Long, parentId: Long, branch: Int?, option: CommandOption) =
        editActions(cmdId) { items ->
            items.updateItem(parentId) { parent ->
                val child = CommandItem(newId(), option.name, option.defaultParameter, option.ic, option.typeId)
                if (branch == null) parent.copy(children = parent.children + child)
                else parent.copy(branches = parent.branches.mapIndexed { index, b ->
                    if (index == branch) b.copy(children = b.children + child) else b
                })
            }
        }

    /** Adds a condition to if/while/wait; [branch] null means the block's own condition list. */
    fun addConditionItem(cmdId: Long, parentId: Long, branch: Int?, option: CommandOption) =
        editActions(cmdId) { items ->
            items.updateItem(parentId) { parent ->
                val condition = CommandItem(newId(), option.name, option.defaultParameter, option.ic, option.typeId)
                if (branch == null) parent.copy(conditions = parent.conditions + condition)
                else parent.copy(branches = parent.branches.mapIndexed { index, b ->
                    if (index == branch) b.copy(conditions = b.conditions + condition) else b
                })
            }
        }

    /** Appends an else-if (with its own condition) or a plain else branch. */
    fun addBranch(cmdId: Long, parentId: Long, withCondition: Boolean) = editActions(cmdId) { items ->
        items.updateItem(parentId) { parent ->
            val branch = CommandBranch()
            parent.copy(branches = parent.branches + branch)
        }
    }

    fun removeBranch(cmdId: Long, parentId: Long, branch: Int) = editActions(cmdId) { items ->
        items.updateItem(parentId) { parent ->
            parent.copy(branches = parent.branches.filterIndexed { index, _ -> index != branch })
        }
    }

    private fun editActions(cmdId: Long, change: (List<CommandItem>) -> List<CommandItem>) =
        update(cmdId) { cmd -> cmd.copy(actions = change(cmd.actions)).let { updated ->
            if (updated.descriptionEdited) updated else updated.copy(desc = "")
        } }

    fun addItem(cmdId: Long, section: CommandSection, option: CommandOption) {
        editItems(cmdId, section) { it + newCommandItem(cmdId, option) }
        if (section == CommandSection.TRIGGERS) update(cmdId) {
            if (it.auto && it.triggers.size == 1) it.copy(category = option.category) else it
        }
    }

    /** 把旧版/未知步骤换成目录里的真实动作，保留它的失败策略。 */
    fun replaceItem(cmdId: Long, section: CommandSection, itemId: Long, option: CommandOption) =
        editItems(cmdId, section) { items ->
            val fresh = newCommandItem(cmdId, option)
            items.map {
                if (it.id == itemId) it.copy(
                    name = option.name,
                    ic = option.ic,
                    parameter = option.defaultParameter,
                    typeId = option.typeId,
                    outputs = fresh.outputs,
                ) else it
            }
        }

    fun setItemOnError(cmdId: Long, section: CommandSection, itemId: Long, onError: com.flowglass.engine.OnError) =
        editItems(cmdId, section) { items -> items.updateItem(itemId) { it.copy(onError = onError) } }

    fun setItemParameter(cmdId: Long, section: CommandSection, itemId: Long, text: String) {
        // One-tap rules have no top-level condition list; block conditions still live in actions.
        val nestedCondition = section == CommandSection.CONDITIONS &&
            find(cmdId)?.actions?.findItem(itemId) != null
        if (nestedCondition) {
            editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(parameter = text) } }
        } else {
            editItems(cmdId, section) { items -> items.updateItem(itemId) { it.copy(parameter = text) } }
        }
    }

    private fun hasOutputPage(meta: com.flowglass.engine.ComponentMeta): Boolean =
        meta.kind != com.flowglass.engine.ComponentKind.CONDITION &&
            com.flowglass.engine.OutputCatalog.allOutputs(meta).isNotEmpty()

    private fun commandOutputNames(cmdId: Long): MutableSet<String> {
        val names = linkedSetOf<String>()
        names += com.flowglass.engine.BuiltInVariables.all.map { it.name }
        val cmd = find(cmdId) ?: return names
        names += localsOf(cmdId).map { it.name }
        names += engineGlobals.keys
        fun walk(items: List<CommandItem>) {
            for (item in items) {
                names += item.outputs.map { it.name }
                walk(item.conditions)
                walk(item.children)
                item.branches.forEach { branch -> walk(branch.conditions); walk(branch.children) }
            }
        }
        walk(cmd.triggers + cmd.conditions + cmd.actions)
        return names
    }

    private fun newCommandItem(cmdId: Long, option: CommandOption): CommandItem {
        val meta = option.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
        val outputs = if (meta != null && hasOutputPage(meta)) {
            com.flowglass.engine.OutputCatalog.bindingsForNew(meta, commandOutputNames(cmdId))
        } else emptyList()
        return CommandItem(newId(), option.name, option.defaultParameter, option.ic, option.typeId, outputs = outputs)
    }

    /** Opens the shared parameter page for an existing component without touching the command yet. */
    fun openComponentEditor(
        cmdId: Long,
        section: CommandSection,
        item: CommandItem,
        parentId: Long? = null,
        branch: Int? = null,
    ): Boolean {
        val meta = item.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it) }
        if (meta?.block in BlockPageKinds) {
            openBlock(item.id)
            return false
        }
        if (meta == null || (meta.params.isEmpty() && !hasOutputPage(meta))) {
            editorNotice = if (meta == null) "未知组件" else "该组件没有可编辑参数或输出"
            return false
        }
        componentDraft = ComponentDraft(cmdId, section, item, item.copy(), parentId, branch)
        if (section == CommandSection.ACTIONS) {
            actionEditingCmd = cmdId
            actionEditing = item.id
        }
        return true
    }

    /** Starts a new component as a private draft; [saveComponentDraft] is what inserts it. */
    fun startComponentDraft(
        cmdId: Long,
        section: CommandSection,
        option: CommandOption,
        parentId: Long? = null,
        branch: Int? = null,
    ): ComponentDraft {
        val item = newCommandItem(cmdId, option)
        val draft = ComponentDraft(
            cmdId, section, item, original = null, parentId = parentId, branch = branch,
            category = option.category,
        )
        componentDraft = draft
        actionEditingCmd = null
        actionEditing = null
        return draft
    }

    fun updateComponentDraft(item: CommandItem) {
        componentEditSession = componentEditSession?.let { it.copy(draft = it.draft.copy(item = item)) }
    }

    /** Replaces only the output bindings of the open draft; references follow on save. */
    fun updateComponentOutputs(outputs: List<com.flowglass.engine.OutputBinding>) {
        val draft = componentDraft ?: return
        updateComponentDraft(draft.item.copy(outputs = outputs))
    }

    /** Block pages edit a saved item directly, not a draft. */
    fun updateBlockOutputs(cmdId: Long, itemId: Long, outputs: List<com.flowglass.engine.OutputBinding>) {
        val old = find(cmdId)?.actions?.findItem(itemId)?.outputs.orEmpty()
        rewriteOutputReferences(cmdId, outputRenames(old, outputs))
        editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(outputs = outputs) } }
    }

    /** 输出变量页写回：动作和触发器都能改；条件没有输出，不会走到这里。 */
    fun updateItemOutputs(
        cmdId: Long,
        section: CommandSection,
        itemId: Long,
        outputs: List<com.flowglass.engine.OutputBinding>,
    ) {
        val old = find(cmdId)?.items(section)?.findItem(itemId)?.outputs.orEmpty()
        rewriteOutputReferences(cmdId, outputRenames(old, outputs))
        if (section == CommandSection.ACTIONS) {
            editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(outputs = outputs) } }
        } else {
            editItems(cmdId, section) { items -> items.updateItem(itemId) { it.copy(outputs = outputs) } }
        }
    }

    /**
     * Output names are per command, so renaming one has to follow every `{旧名}` written in
     * that command. `{{旧名}}` (escaped literal) and `{global.旧名}` stay untouched.
     */
    private fun outputRenames(
        old: List<com.flowglass.engine.OutputBinding>,
        new: List<com.flowglass.engine.OutputBinding>,
    ): Map<String, String> {
        if (old.isEmpty() || old == new) return emptyMap()
        val newNames = new.map { it.name }.toSet()
        val renames = linkedMapOf<String, String>()
        for (before in old) {
            val after = new.firstOrNull { it.key == before.key } ?: continue
            if (before.name != after.name && before.name !in newNames) renames[before.name] = after.name
        }
        return renames
    }

    private fun rewriteOutputReferences(cmdId: Long, renames: Map<String, String>) {
        if (renames.isEmpty()) return
        update(cmdId) { command ->
            command.copy(
                triggers = command.triggers.map { it.withRenamedOutputs(renames) },
                conditions = command.conditions.map { it.withRenamedOutputs(renames) },
                actions = command.actions.map { it.withRenamedOutputs(renames) },
            )
        }
    }

    private fun CommandItem.withRenamedOutputs(renames: Map<String, String>): CommandItem {
        fun rewrite(text: String): String {
            if ('{' !in text) return text
            return outputTokenPattern.replace(text) { match ->
                renames[match.groupValues[1]]?.let { "{$it}" } ?: match.value
            }
        }
        return copy(
            parameter = rewrite(parameter),
            children = children.map { it.withRenamedOutputs(renames) },
            conditions = conditions.map { it.withRenamedOutputs(renames) },
            branches = branches.map { branch ->
                branch.copy(
                    conditions = branch.conditions.map { it.withRenamedOutputs(renames) },
                    children = branch.children.map { it.withRenamedOutputs(renames) },
                )
            },
        )
    }

    private val outputTokenPattern = Regex("""(?<!\{)\{([^{}]+)\}(?!\})""")

    /** Adds a component without opening the parameter page (blocks and parameterless items). */
    fun addComponentDirect(
        cmdId: Long,
        section: CommandSection,
        option: CommandOption,
        parentId: Long? = null,
        branch: Int? = null,
    ): Long {
        val item = newCommandItem(cmdId, option)
        insertDraftItem(ComponentDraft(
            cmdId, section, item, original = null, parentId = parentId, branch = branch,
            category = option.category,
        ))
        return item.id
    }

    fun cancelComponentDraft() {
        componentDraft = null
        actionEditing = null
        actionEditingCmd = null
    }

    fun saveComponentDraft(): Boolean {
        val session = componentEditSession ?: return false
        if (session.rawParameters.error != null) return false
        var draft = session.draft
        val renames = outputRenames(draft.original?.outputs.orEmpty(), draft.item.outputs)
        if (renames.isNotEmpty()) {
            // Discard-safe: references move only when the draft is committed, not on 保存输出.
            rewriteOutputReferences(draft.cmdId, renames)
            draft = draft.copy(item = draft.item.withRenamedOutputs(renames))
        }
        if (draft.isNew) insertDraftItem(draft) else replaceDraftItem(draft)
        componentDraft = null
        actionEditing = null
        actionEditingCmd = null
        return true
    }

    private fun insertDraftItem(draft: ComponentDraft) {
        val item = draft.item
        when (draft.section) {
            CommandSection.TRIGGERS -> {
                editItems(draft.cmdId, draft.section) { it + item }
                draft.category?.let { category ->
                    update(draft.cmdId) { command ->
                        if (command.auto && command.triggers.size == 1) command.copy(category = category) else command
                    }
                }
            }
            CommandSection.CONDITIONS -> if (draft.parentId == null) {
                editItems(draft.cmdId, draft.section) { it + item }
            } else {
                editActions(draft.cmdId) { items ->
                    items.updateItem(draft.parentId) { parent ->
                        if (draft.branch == null) parent.copy(conditions = parent.conditions + item)
                        else parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                            if (index == draft.branch) branch.copy(conditions = branch.conditions + item) else branch
                        })
                    }
                }
            }
            CommandSection.ACTIONS -> if (draft.parentId == null) {
                editActions(draft.cmdId) { it + item }
            } else {
                editActions(draft.cmdId) { items ->
                    items.updateItem(draft.parentId) { parent ->
                        if (draft.branch == null) parent.copy(children = parent.children + item)
                        else parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                            if (index == draft.branch) branch.copy(children = branch.children + item) else branch
                        })
                    }
                }
            }
        }
    }

    private fun replaceDraftItem(draft: ComponentDraft) {
        if (draft.section == CommandSection.ACTIONS || draft.parentId != null) {
            editActions(draft.cmdId) { items -> items.updateItem(draft.item.id) { draft.item } }
        } else {
            editItems(draft.cmdId, draft.section) { items -> items.updateItem(draft.item.id) { draft.item } }
        }
    }

    fun toggleCollapsed(cmdId: Long, itemId: Long) =
        editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(collapsed = !it.collapsed) } }

    internal fun ruleIdFor(cmdId: Long): String? =
        engineUi.presentation.entries.firstOrNull { it.value.legacyId == cmdId }?.key

    /** Materializes the canonical owner for a live command using the mapper's stable rule ID. */
    private fun ensureEngineRule(cmd: Cmd): String {
        ruleIdFor(cmd.id)?.let { return it }
        val ruleId = com.flowglass.engine.LegacyCommandMigration.uuidForLegacyId(cmd.id)
        if (engineRules.none { it.id == ruleId }) {
            engineRules = engineRules + com.flowglass.engine.Rule(
                id = ruleId,
                name = cmd.title,
                description = cmd.desc,
                type = if (cmd.auto) com.flowglass.engine.RuleType.AUTO else com.flowglass.engine.RuleType.MANUAL,
                enabled = cmd.enabled,
                runMode = cmd.runMode,
                triggerMatch = cmd.triggerMatch,
            )
        }
        if (engineUi.presentation[ruleId] == null) {
            engineUi = engineUi.copy(
                presentation = engineUi.presentation + (ruleId to presentationFor(cmd)),
            )
        }
        return ruleId
    }

    private fun presentationFor(cmd: Cmd): com.flowglass.engine.RulePresentation {
        val items = (cmd.triggers + cmd.conditions + cmd.actions).allItems()
        return com.flowglass.engine.RulePresentation(
            category = cmd.category,
            userCategoryId = cmd.userCategoryId,
            icon = cmd.ic.name,
            pinned = cmd.pinned,
            lastRun = cmd.lastRun,
            descriptionEdited = cmd.descriptionEdited,
            legacyId = cmd.id,
            items = items.associate { it.id to com.flowglass.engine.ComponentPresentation(it.id, it.ic.name) },
            collapsed = items.filter { it.collapsed }.map { it.id },
        )
    }

    fun localsOf(cmdId: Long): List<com.flowglass.engine.LocalVariable> =
        engineRules.firstOrNull { it.id == ruleIdFor(cmdId) }?.locals.orEmpty()

    fun allCommands(): List<Cmd> = autoCmds + oneTaps

    fun renameVariable(ownerId: Long?, oldName: String, newName: String, scope: com.flowglass.engine.VariableScope): Boolean {
        if (oldName == newName) return true
        if (scope != VariableScope.LOCAL && scope != VariableScope.GLOBAL) return false
        val ownerRuleId = if (scope == VariableScope.LOCAL) {
            ownerId?.let(::ruleIdFor) ?: return false
        } else null
        // Rewrite only what actually resolves to this definition: a local belongs to one rule, a
        // global is shadowed by a same-named local, and explicit `rule.`/`global.` prefixes must
        // follow the rename even when the bare form does not point at it. action.set_var.name is
        // a semantic write target, not a `{token}` read, so it is handled separately below.
        // Validate the whole document before touching any command. A partial rewrite can move a
        // write to the new name while leaving its paired read (or a runtime-local binding) on the
        // old name, which silently writes the wrong scope. If any reference is ambiguous, cancel
        // the rename and ask the user to disambiguate instead of committing a half-migration.
        var unresolved = false
        fun renamed(list: List<Cmd>): List<Cmd> = list.map { cmd ->
            val ruleId = ruleIdFor(cmd.id)
            if (scope == VariableScope.LOCAL && ruleId != ownerRuleId) return@map cmd
            val locals = engineRules.firstOrNull { it.id == ruleId }?.locals.orEmpty()
            renameTokens(cmd, oldName, newName, scope,
                locals.any { it.name == oldName }, locals.any { it.name == newName },
                onUnresolved = { unresolved = true })
        }
        val renamedAuto = renamed(autoCmds)
        val renamedOneTaps = renamed(oneTaps)
        if (unresolved) {
            variableRenameContext?.let { context ->
                Toast.makeText(
                    context,
                    "改名未执行：检测到无法安全判定的脚本或赋值引用，请先手动消歧后重试。",
                    Toast.LENGTH_LONG,
                ).show()
            }
            return false
        }
        autoCmds.clear()
        autoCmds.addAll(renamedAuto)
        oneTaps.clear()
        oneTaps.addAll(renamedOneTaps)
        if (ownerRuleId != null) {
            engineRules = engineRules.map { rule ->
                if (rule.id != ownerRuleId) rule else rule.copy(
                    locals = rule.locals.map { if (it.name == oldName) it.copy(name = newName) else it },
                )
            }
        } else if (scope == com.flowglass.engine.VariableScope.GLOBAL) {
            engineGlobals = engineGlobals.mapKeys { if (it.key == oldName) newName else it.key }
            engineGlobalMeta = engineGlobalMeta.mapKeys { if (it.key == oldName) newName else it.key }
        }
        return true
    }

    fun deleteVariable(ownerId: Long?, name: String, scope: com.flowglass.engine.VariableScope) {
        if (scope == com.flowglass.engine.VariableScope.LOCAL) {
            val ruleId = ownerId?.let(::ruleIdFor)
            engineRules = engineRules.map { rule ->
                if (ruleId != null && rule.id != ruleId) rule
                else rule.copy(locals = rule.locals.filterNot { it.name == name })
            }
        } else if (scope == com.flowglass.engine.VariableScope.GLOBAL) {
            removeGlobal(name)
        }
    }

    fun setVariableType(ownerId: Long?, name: String, type: com.flowglass.engine.VariableType, scope: com.flowglass.engine.VariableScope) {
        if (scope == com.flowglass.engine.VariableScope.LOCAL && ownerId != null) {
            val ruleId = ruleIdFor(ownerId) ?: return
            engineRules = engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.map {
                        if (it.name == name) it.copy(type = type.storageKey) else it
                    },
                )
            }
        } else if (scope == com.flowglass.engine.VariableScope.GLOBAL) {
            val meta = engineGlobalMeta[name] ?: com.flowglass.engine.GlobalVariableMeta()
            engineGlobalMeta = engineGlobalMeta + (name to meta.copy(type = type.storageKey))
        }
    }

    fun setVariableNote(ownerId: Long?, name: String, note: String, scope: com.flowglass.engine.VariableScope) {
        if (scope == com.flowglass.engine.VariableScope.LOCAL && ownerId != null) {
            val ruleId = ruleIdFor(ownerId) ?: return
            engineRules = engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.map { if (it.name == name) it.copy(note = note) else it },
                )
            }
        } else if (scope == com.flowglass.engine.VariableScope.GLOBAL) {
            val meta = engineGlobalMeta[name] ?: com.flowglass.engine.GlobalVariableMeta()
            engineGlobalMeta = engineGlobalMeta + (name to meta.copy(note = note))
        }
    }

    fun setVariableValue(ownerId: Long?, name: String, value: String, scope: com.flowglass.engine.VariableScope) {
        val rawType = if (scope == com.flowglass.engine.VariableScope.LOCAL) {
            val ruleId = ownerId?.let(::ruleIdFor) ?: return
            engineRules.firstOrNull { it.id == ruleId }?.locals?.firstOrNull { it.name == name }?.type
        } else if (scope == com.flowglass.engine.VariableScope.GLOBAL) {
            engineGlobalMeta[name]?.type
        } else null
        val type = com.flowglass.engine.VariableType.fromStorage(rawType)
            ?: com.flowglass.engine.VariableType.TEXT
        val parsed = runCatching { com.flowglass.engine.VariableValues.parse(value, type) }.getOrNull() ?: return
        val json = com.flowglass.engine.VariableValues.toJson(parsed)
        if (scope == com.flowglass.engine.VariableScope.LOCAL && ownerId != null) {
            val ruleId = ruleIdFor(ownerId) ?: return
            engineRules = engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.map {
                        if (it.name == name) it.copy(initial = json) else it
                    },
                )
            }
        } else if (scope == com.flowglass.engine.VariableScope.GLOBAL) {
            engineGlobals = engineGlobals + (name to json)
            engineGlobalMeta = engineGlobalMeta + (name to (engineGlobalMeta[name] ?: com.flowglass.engine.GlobalVariableMeta()))
        }
    }

    /**
     * Applies the variable detail dialog to the live document as a field-level merge.
     *
     * [original] is the row the dialog captured when it opened; the remaining arguments are the
     * fields currently shown to the user. A field the user did not edit keeps whatever the engine
     * or another page wrote while the dialog was open, so saving only the note cannot roll back a
     * value written by a running command. Returns an error message without writing anything when
     * the same field was changed on both sides, or when the variable no longer exists.
     */
    internal fun saveVariableEdits(
        original: VariableOption,
        name: String,
        type: com.flowglass.engine.VariableType,
        note: String,
        value: String,
    ): String? {
        if (original.scope != com.flowglass.engine.VariableScope.LOCAL &&
            original.scope != com.flowglass.engine.VariableScope.GLOBAL
        ) return "内置变量和输出变量不能在这里修改"
        val current = VariableCatalog.forManager(this).firstOrNull {
            it.scope == original.scope && it.ownerId == original.ownerId && it.name == original.name
        } ?: return "变量已被删除，未保存"
        val conflict = "变量已在后台更新，保存冲突：请关闭后重新打开确认最新值"
        val typeChanged = type != original.type
        val noteChanged = note != original.note
        val valueChanged = value != original.value
        if (typeChanged && current.type != original.type && type != current.type) return conflict
        if (noteChanged && current.note != original.note && note != current.note) return conflict
        if (valueChanged && current.value != original.value && value != current.value) return conflict
        // A type change re-encodes the live value when the user did not edit it.
        val valueToWrite = if (valueChanged) value else current.value
        if (typeChanged || valueChanged) {
            val parseError = runCatching {
                com.flowglass.engine.VariableValues.parse(valueToWrite, type)
            }.exceptionOrNull()?.message
            if (parseError != null) return parseError
        }
        if (name != original.name) {
            val renamed = renameVariable(original.ownerId, original.name, name, original.scope)
            if (!renamed) return "改名未执行：存在无法安全判定的引用，请先手动消歧后重试"
        }
        if (typeChanged) setVariableType(original.ownerId, name, type, original.scope)
        if (noteChanged) setVariableNote(original.ownerId, name, note, original.scope)
        if (typeChanged || valueChanged) setVariableValue(original.ownerId, name, valueToWrite, original.scope)
        return null
    }

    private fun renameTokens(
        cmd: Cmd,
        oldName: String,
        newName: String,
        scope: VariableScope,
        oldNameIsLocal: Boolean,
        newNameIsLocal: Boolean,
        onUnresolved: () -> Unit,
    ): Cmd {
        // Runtime locals can be introduced inside a branch, in a loop, or by either script host.
        // Do not infer execution order from a tree walk. Calls to another rule have their own scopes.
        val actions = if (scope == VariableScope.GLOBAL) cmd.actions.allItems() else emptyList()
        val hasScript = actions.any { it.typeId == "action.script" || it.typeId == "action.java_code" }
        val runtimeLocals = actions.mapNotNull { action ->
            if (action.typeId != "action.set_var") return@mapNotNull null
            val meta = CommandCatalog.meta(action.typeId) ?: return@mapNotNull null
            val name = runCatching { ParameterCodec.parseComponent(meta, action.parameter)["name"] as? JsonPrimitive }
                .getOrNull()?.content ?: return@mapNotNull null
            val cleaned = name.trim().removeSurrounding("{", "}")
            cleaned.takeIf { it.startsWith("rule.") }?.removePrefix("rule.")
        }.toSet()
        val oldMayBeLocal = hasScript || oldName in runtimeLocals
        val newMayBeLocal = hasScript || newName in runtimeLocals
        val bareReplacement = if (scope == VariableScope.GLOBAL && newNameIsLocal) "global.$newName" else newName
        fun resolve(raw: String): String? = when (scope) {
            VariableScope.LOCAL -> when (raw) {
                oldName -> newName
                "rule.$oldName" -> "rule.$newName"
                else -> null
            }
            VariableScope.GLOBAL -> when {
                raw == "global.$oldName" -> "global.$newName"
                raw == oldName && !oldNameIsLocal -> bareReplacement
                else -> null
            }
            else -> null
        }
        fun renameName(raw: String, actionTarget: Boolean, exactRead: Boolean = false): String {
            // Mirrors RunScopes.setNamed: explicit scopes first, otherwise an existing local
            // shadows the global even when the action's fallback creation scope is global.
            val trimmed = if (exactRead) raw else raw.trim()
            val name = if (exactRead) raw else trimmed.removeSurrounding("{", "}")
            val prefix = when {
                name.startsWith("global.") -> "global."
                name.startsWith("rule.") -> "rule."
                actionTarget && name.startsWith("run.") -> "run."
                else -> ""
            }
            if (name.removePrefix(prefix) != oldName) return raw
            val isLocal = when (prefix) {
                "global." -> false
                "rule." -> true
                else -> oldNameIsLocal
            }
            if (isLocal != (scope == VariableScope.LOCAL)) return raw
            val bare = prefix.isEmpty() || prefix == "run."
            if (scope == VariableScope.GLOBAL && bare && (!actionTarget || oldMayBeLocal)) {
                onUnresolved()
                return raw
            }
            val replacement = if (scope == VariableScope.GLOBAL && bare && (newNameIsLocal || newMayBeLocal))
                "global.$newName" else prefix + newName
            val start = raw.indexOf(trimmed) + if (trimmed == name) 0 else 1
            return raw.replaceRange(start, start + name.length, replacement)
        }
        fun actionValue(name: String): String? {
            if (scope == VariableScope.GLOBAL && name == oldName && !oldNameIsLocal && oldMayBeLocal) {
                onUnresolved()
                return null
            }
            if (scope == VariableScope.GLOBAL && name == oldName && !oldNameIsLocal && newMayBeLocal) {
                return "global.$newName"
            }
            return resolve(name)
        }
        fun javascript(source: String): String = rewriteJavaScriptVariableNames(source, ::resolve,
            rename = { renameName(it, actionTarget = false) }, onUnresolved = onUnresolved)
        fun java(source: String): String {
            val context = variableRenameContext
            // A new source hash would otherwise treat pending imported Java as user-authored.
            if (context == null || JavaCodeGate.isPending(context, source.trim())) {
                if (oldName in source) onUnresolved()
                return source
            }
            return rewriteJavaHostVariableNames(source,
                rename = { raw, read -> renameName(raw, actionTarget = false, exactRead = read) },
                isUncertainRead = { it != it.trim().removeSurrounding("{", "}") &&
                    (it.trim().removeSurrounding("{", "}").let { name -> name == oldName ||
                        name == "global.$oldName" || name == "rule.$oldName" }) },
                onUnresolved = onUnresolved)
        }
        fun item(value: CommandItem): CommandItem {
            val parameter = when (value.typeId) {
                "action.set_var" -> renameSetVariableParameter(value.parameter,
                    { renameName(it, actionTarget = true) }, ::actionValue)
                "action.script" -> rewriteJsonStrings(value.parameter, mapOf("script" to ::javascript))
                    ?: javascript(value.parameter)
                "action.root_shell" -> rewriteVariableTokens(value.parameter, ::resolve, RenameTokenMode.SHELL)
                "action.java_code" -> rewriteJsonStrings(value.parameter, mapOf("code" to ::java))
                    ?: java(value.parameter)
                else -> rewriteVariableTokens(value.parameter, ::resolve)
            }
            return value.copy(
                parameter = parameter,
                children = value.children.map(::item),
                conditions = value.conditions.map(::item),
                branches = value.branches.map { branch ->
                    branch.copy(children = branch.children.map(::item), conditions = branch.conditions.map(::item))
                },
            )
        }
        return cmd.copy(
            triggers = cmd.triggers.map(::item),
            conditions = cmd.conditions.map(::item),
            actions = cmd.actions.map(::item),
        )
    }

    fun setLocal(cmdId: Long, name: String, value: String, type: String = "text") {
        // The editor's add button materializes the rule, but a live command may still reach this
        // path after being built directly or loaded without its sidecar. Resolve by the stable id
        // instead of refusing the edit; only a missing command keeps the user-facing notice.
        val id = ruleIdFor(cmdId) ?: find(cmdId)?.let(::ensureEngineRule) ?: run {
            editorNotice = "这条指令还没有存档，先返回列表再进来就能编辑变量"
            return
        }
        engineRules = engineRules.map { rule ->
            if (rule.id != id) rule else {
                val index = rule.locals.indexOfFirst { it.name == name }
                val previous = rule.locals.getOrNull(index)
                val variable = if (previous != null) {
                    previous.copy(type = type, initial = kotlinx.serialization.json.JsonPrimitive(value))
                } else {
                    com.flowglass.engine.LocalVariable(
                        name = name, type = type, initial = kotlinx.serialization.json.JsonPrimitive(value),
                    )
                }
                val locals = if (index >= 0) rule.locals.toMutableList().also { it[index] = variable }
                else rule.locals + variable
                rule.copy(locals = locals)
            }
        }
    }

    fun removeLocal(cmdId: Long, name: String) {
        val id = ruleIdFor(cmdId) ?: return
        engineRules = engineRules.map { rule ->
            if (rule.id != id) rule else rule.copy(locals = rule.locals.filterNot { it.name == name })
        }
    }

    fun setGlobal(name: String, value: String) {
        engineGlobals = engineGlobals + (name to kotlinx.serialization.json.JsonPrimitive(value))
        engineGlobalMeta = engineGlobalMeta + (name to (engineGlobalMeta[name] ?: com.flowglass.engine.GlobalVariableMeta()))
    }

    /** The quick-add buttons allocate at click time, not from the number of rows last drawn. */
    internal fun addEditorVariable(cmdId: Long, scope: com.flowglass.engine.VariableScope) {
        val prefix = when (scope) {
            com.flowglass.engine.VariableScope.LOCAL -> "var"
            com.flowglass.engine.VariableScope.GLOBAL -> "g"
            else -> return
        }
        val occupied = VariableCatalog.forManager(this).mapTo(mutableSetOf()) { it.name }
        var suffix = 1
        while ("$prefix$suffix" in occupied) suffix++
        createVariable(scope, cmdId, "$prefix$suffix", "text", "", "")
    }

    /** Creates a user variable from the management page without requiring the set-var action. */
    fun createVariable(
        scope: com.flowglass.engine.VariableScope,
        commandId: Long?,
        name: String,
        type: String,
        note: String,
        value: String,
    ) {
        val variableType = com.flowglass.engine.VariableType.fromStorage(type) ?: return
        val initial = com.flowglass.engine.VariableValues.toJson(
            com.flowglass.engine.VariableValues.parse(value, variableType),
        )
        when (scope) {
            com.flowglass.engine.VariableScope.OUTPUT -> return
            com.flowglass.engine.VariableScope.GLOBAL -> {
                if (name in engineGlobals) return
                engineGlobals = engineGlobals + (name to initial)
                engineGlobalMeta = engineGlobalMeta + (
                    name to com.flowglass.engine.GlobalVariableMeta(type = variableType.storageKey, note = note)
                )
            }
            com.flowglass.engine.VariableScope.LOCAL -> {
                val command = commandId?.let(::find) ?: return
                val ruleId = ensureEngineRule(command)
                engineRules = engineRules.map { rule ->
                    if (rule.id != ruleId || rule.locals.any { it.name == name }) rule else rule.copy(
                        locals = rule.locals + com.flowglass.engine.LocalVariable(
                            name = name,
                            type = variableType.storageKey,
                            initial = initial,
                            note = note,
                        ),
                    )
                }
            }
            com.flowglass.engine.VariableScope.BUILTIN -> Unit
        }
    }

    fun removeGlobal(name: String) {
        engineGlobals = engineGlobals - name
        engineGlobalMeta = engineGlobalMeta - name
    }

    fun moveItem(cmdId: Long, section: CommandSection, itemId: Long, delta: Int) =
        editItems(cmdId, section) { items -> items.moveItem(itemId, delta) }

    /** Commits a long-press reorder in one write instead of one write per drag delta. */
    fun moveItemTo(cmdId: Long, section: CommandSection, itemId: Long, newIndex: Int) =
        editItems(cmdId, section) { items -> items.moveItemTo(itemId, newIndex) }

    private fun canHost(item: CommandItem): Boolean {
        val block = item.typeId?.let { com.flowglass.engine.BuiltInComponents.registry().find(it)?.block }
        return block == com.flowglass.engine.BlockKind.IF || block == com.flowglass.engine.BlockKind.LOOP
    }

    fun moveIntoPreviousBlock(cmdId: Long, itemId: Long) =
        editItems(cmdId, CommandSection.ACTIONS) { items -> items.moveIntoPreviousBlock(itemId, ::canHost) }

    fun moveOutOfBlock(cmdId: Long, itemId: Long) =
        editItems(cmdId, CommandSection.ACTIONS) { items -> items.moveOutOfBlock(itemId) }

    fun canMoveIntoPreviousBlock(cmdId: Long, itemId: Long): Boolean =
        find(cmdId)?.actions?.canMoveIntoPreviousBlock(itemId, ::canHost) == true

    fun removeItem(cmdId: Long, section: CommandSection, itemId: Long) =
        editItems(cmdId, section) { items -> items.removeItem(itemId) }

    /** Deletes a trigger or a top-level condition and keeps the command for the undo bar. */
    fun removeItemWithUndo(cmdId: Long, section: CommandSection, itemId: Long) {
        if (section == CommandSection.ACTIONS) {
            removeActionItemWithUndo(cmdId, itemId)
            return
        }
        val before = find(cmdId) ?: return
        val list = before.items(section)
        val index = list.indexOfFirst { it.id == itemId }
        val item = list.getOrNull(index) ?: return
        editItems(cmdId, section) { items -> items.removeItem(itemId) }
        undo = UndoInfo(
            before, index = -1, label = item.name,
            patch = { cmd ->
                val items = cmd.items(section).toMutableList()
                items.add(index.coerceIn(0, items.size), item)
                cmd.withItems(section, items)
            },
        )
    }

    /** Deletes an action step and keeps the whole command snapshot for the undo bar. */
    fun removeActionItemWithUndo(cmdId: Long, itemId: Long) {
        val before = find(cmdId) ?: return
        val item = before.actions.findItem(itemId) ?: return
        val slot = before.actions.locateStep(itemId) ?: return
        editActions(cmdId) { items -> items.removeItem(itemId) }
        undo = UndoInfo(
            before, index = -1, label = item.name,
            patch = { cmd -> cmd.copy(actions = insertStep(cmd.actions, slot, item)) },
        )
    }

    /** Removes a condition nested in a block (branch null) or in an else-if branch. */
    fun removeConditionItem(cmdId: Long, parentId: Long, branch: Int?, conditionId: Long) =
        editActions(cmdId) { items ->
            items.updateItem(parentId) { parent ->
                if (branch == null) parent.copy(conditions = parent.conditions.filterNot { it.id == conditionId })
                else parent.copy(branches = parent.branches.mapIndexed { index, b ->
                    if (index == branch) b.copy(conditions = b.conditions.filterNot { it.id == conditionId }) else b
                })
            }
        }

    /** Same as [removeConditionItem], with the whole command kept for the undo bar. */
    fun removeConditionItemWithUndo(cmdId: Long, parentId: Long, branch: Int?, conditionId: Long) {
        val before = find(cmdId) ?: return
        val parent = before.actions.findActionNode(parentId) ?: return
        val condition = if (branch == null) parent.conditions.firstOrNull { it.id == conditionId }
        else parent.branches.getOrNull(branch)?.conditions?.firstOrNull { it.id == conditionId }
        if (condition == null) return
        val slot = before.actions.locateCondition(conditionId) ?: return
        removeConditionItem(cmdId, parentId, branch, conditionId)
        undo = UndoInfo(
            before, index = -1, label = condition.name,
            patch = { cmd -> cmd.copy(actions = insertCondition(cmd.actions, slot, condition)) },
        )
    }

    /**
     * Moves one action step between any two lists. Returns false for a no-op or invalid target
     * (self/descendant, non-container, bad branch or index) without writing state.
     */
    fun moveActionTo(
        cmdId: Long,
        sourceId: Long,
        targetParentId: Long?,
        targetBranch: Int?,
        targetIndex: Int,
    ): Boolean {
        val before = find(cmdId) ?: return false
        val source = before.actions.findActionNode(sourceId) ?: return false
        val origin = before.actions.locateStep(sourceId) ?: return false
        val moved = before.actions.moveActionTo(sourceId, targetParentId, targetBranch, targetIndex) ?: return false
        if (moved == before.actions) return false
        update(cmdId) { cmd ->
            val updated = cmd.copy(actions = moved)
            if (updated.descriptionEdited) updated else updated.copy(desc = "")
        }
        undo = UndoInfo(
            before, index = -1, label = source.name,
            message = "已移动「${source.name}」",
            patch = { cmd ->
                val reverted = cmd.actions.moveActionTo(sourceId, origin.parentId, origin.branch, origin.index)
                if (reverted != null) cmd.copy(actions = reverted) else cmd
            },
        )
        return true
    }

    /** Commits one drag result; [parentId] null means the top-level action list. */
    fun moveStepTo(cmdId: Long, parentId: Long?, branch: Int?, itemId: Long, newIndex: Int) =
        editActions(cmdId) { items ->
            if (parentId == null) items.moveItemTo(itemId, newIndex)
            else items.updateItem(parentId) { parent ->
                if (branch == null) parent.copy(children = parent.children.moveItemTo(itemId, newIndex))
                else parent.copy(branches = parent.branches.mapIndexed { index, b ->
                    if (index == branch) b.copy(children = b.children.moveItemTo(itemId, newIndex)) else b
                })
            }
        }

    private fun editItems(id: Long, section: CommandSection, change: (List<CommandItem>) -> List<CommandItem>) =
        update(id) { cmd ->
            if (!cmd.auto && section != CommandSection.ACTIONS) cmd
            else {
                val items = change(cmd.items(section))
                if (items == cmd.items(section)) return@update cmd
                val updated = when (section) {
                    CommandSection.TRIGGERS -> cmd.copy(triggers = items)
                    CommandSection.CONDITIONS -> cmd.copy(conditions = items)
                    CommandSection.ACTIONS -> cmd.copy(actions = items)
                }
                if (updated.descriptionEdited) updated else updated.copy(desc = "")
            }
        }

    // engine
    var running by mutableStateOf(saved?.running ?: true)
        private set
    /** Epoch millis the engine last started; persisted so 运行时长 survives recreation. */
    var engineStartedAt by mutableLongStateOf(saved?.engineUi?.startedAt ?: 0)
        private set

    init { if (running && engineStartedAt == 0L) engineStartedAt = nowEpochMs() }

    fun setEngineRunning(on: Boolean) {
        if (running == on) return
        running = on
        if (on) engineStartedAt = nowEpochMs()
    }
    /** Bumped when a permission prompt returns; the trigger host re-evaluates blocked rules. */
    var permissionsEpoch by mutableIntStateOf(0)
    var mode by mutableIntStateOf(saved?.mode ?: 1)
    var accessibility by mutableStateOf(true)

    // lists
    val autoCmds = mutableStateListOf<Cmd>().apply { addAll(saved?.autoCmds.orEmpty().filterNot { it.isBlankDefaultDraft() }.map { it.withClearedGeneratedDescription() }) }
    val oneTaps = mutableStateListOf<Cmd>().apply { addAll(saved?.oneTaps.orEmpty().filterNot { it.isBlankDefaultDraft() }.map { it.withClearedGeneratedDescription() }) }
    var autoFilter by mutableIntStateOf(0) // legacy navigation compatibility
    internal var categoryNavigationRestored = false
    var autoCategoryId by mutableStateOf<String?>(null)
    var oneTapCategoryId by mutableStateOf<String?>(null)
    var onlyEnabled by mutableStateOf(false)
    internal var categoryCreatingAuto by mutableStateOf<Boolean?>(null)
    internal var categoryAssigningId by mutableStateOf<Long?>(null)
    private val executionTokens = mutableMapOf<Long, MutableSet<Any>>()
    private val executionJobs = mutableMapOf<Long, MutableList<kotlinx.coroutines.Job>>()

    /**
     * 文档世代：恢复/导入会整份替换规则和变量。旧世代的任务即使已经算完，也不能把结果写进
     * 新文档（同名 ruleId/cmdId 会命中新规则），更不能追加历史或刷新 lastRun。
     */
    internal var documentEpoch = 0
        private set
    val executing = mutableStateMapOf<Long, Int>() // id -> 1 running, 2 done, 3 failed
    val executionMessages = mutableStateMapOf<Long, String>()
    val logs = mutableStateListOf<RunLog>().apply { addAll(saved?.logs.orEmpty()) }

    init {
        if (saved != null) {
            reserveIds(saved)
            normalizeLegacyBranches()
        }
    }

    /** Old if-blocks with else-if branches become nested if-blocks before any page opens. */
    private fun normalizeLegacyBranches() {
        fun normalize(cmd: Cmd): Cmd {
            val actions = cmd.actions.normalizeUiElseIfBranches(::newId)
            return if (actions == cmd.actions) cmd else cmd.copy(actions = actions)
        }
        for (list in arrayOf(autoCmds, oneTaps)) {
            for (index in list.indices) list[index] = normalize(list[index])
        }
    }

    // search (null = closed)
    var query by mutableStateOf<String?>(null)

    fun matches(c: Cmd): Boolean {
        val q = query?.trim().orEmpty()
        return q.isEmpty() || c.title.contains(q, true) || c.desc.contains(q, true) ||
            (c.triggers + c.conditions + c.actions).allItems().any { it.display.contains(q, true) }
    }

    fun itemById(cmdId: Long, id: Long): CommandItem? = find(cmdId)?.let {
        (it.triggers + it.conditions + it.actions).findItem(id)
    }

    /** Cancels a running execution; the job records no result, matching a manual stop. */
    fun stopExecution(cmdId: Long) {
        val cmd = find(cmdId) ?: return
        cancelExecution(cmdId)
        executing[cmdId] = 0
        executionMessages[cmdId] = "已手动停止"
        logs.add(0, RunLog(newId(), cmd.title, "手动停止", now(), false, cmd.ic, "已手动停止", emptyList(), skipped = true, at = nowEpochMs()))
        if (logs.size > 50) logs.removeAt(logs.lastIndex)
    }

    /** Cancels every active run without adding a manual-stop log row (used by RESTART). */
    fun cancelExecution(cmdId: Long) {
        executionJobs.remove(cmdId)?.forEach { it.cancel() }
        executionTokens.remove(cmdId)
        executing.remove(cmdId)
        executionMessages.remove(cmdId)
    }

    fun activeExecutionCount(cmdId: Long): Int = executionJobs[cmdId]?.size ?: 0

    // overlays
    var menu by mutableStateOf<MenuReq?>(null)
    var historyOpen by mutableStateOf(false)
    var renaming by mutableStateOf<Cmd?>(null)
    var undo by mutableStateOf<UndoInfo?>(null)

    // settings
    var settingsPage by mutableIntStateOf(0)
    var root by mutableStateOf<RootInfo?>(null)

    fun listFor(auto: Boolean): MutableList<Cmd> = if (auto) autoCmds else oneTaps

    fun find(id: Long): Cmd? = autoCmds.firstOrNull { it.id == id } ?: oneTaps.firstOrNull { it.id == id }

    /** Display order: pinned first, otherwise original order. */
    fun sorted(auto: Boolean): List<Cmd> = listFor(auto).sortedByDescending { it.pinned }

    /**
     * Replaces the whole in-memory document after an import/restore has been fully validated.
     * The restored ids are reserved before publishing: a backup from another install may carry
     * ids far above this process's counter, and the next allocation must not collide with them.
     */
    internal fun replaceWith(converted: PersistedAppState) {
        // Reserve ids first: allocation can fail, and that failure must not have cancelled the
        // running jobs or cleared the live document yet.
        reserveIds(converted)
        pendingExportText = null
        pendingImportJson = null
        pendingShareJson = null
        sharingCmdId = null
        // 恢复屏障：先让旧世代失效并取消在途任务，再发布新文档。
        documentEpoch++
        executionJobs.values.flatten().forEach { it.cancel() }
        executionJobs.clear()
        executionTokens.clear()
        executing.clear()
        executionMessages.clear()
        undo = null
        historyOpen = false
        menu = null
        renaming = null
        root = null
        autoCmds.clear(); autoCmds.addAll(converted.autoCmds)
        oneTaps.clear(); oneTaps.addAll(converted.oneTaps)
        logs.clear(); logs.addAll(converted.logs)
        engineRules = converted.engineRules
        engineUi = converted.engineUi
        engineGlobals = converted.engineGlobals
        engineGlobalMeta = converted.engineGlobalMeta
        running = converted.running
        mode = converted.mode
        engineStartedAt = converted.engineUi.startedAt
    }

    private fun update(id: Long, f: (Cmd) -> Cmd) {
        for (l in arrayOf(autoCmds, oneTaps)) {
            val i = l.indexOfFirst { it.id == id }
            if (i >= 0) { l[i] = f(l[i]); return }
        }
    }

    fun setEnabled(id: Long, on: Boolean) = update(id) { it.copy(enabled = on) }
    fun setTriggerMatch(id: Long, mode: com.flowglass.engine.MatchMode) =
        update(id) { it.copy(triggerMatch = it.triggerMatch.copy(mode = mode)) }
    fun setTriggerWindow(id: Long, seconds: Int) =
        update(id) { it.copy(triggerMatch = it.triggerMatch.copy(windowSeconds = seconds.coerceIn(1, 3600))) }
    fun setRunMode(id: Long, mode: com.flowglass.engine.RunMode) =
        update(id) { it.copy(runMode = mode) }
    fun setExecutionSide(id: Long, side: String) =
        update(id) { it.copy(executionSide = side) }
    fun togglePin(id: Long) = update(id) { it.copy(pinned = !it.pinned) }
    fun rename(id: Long, title: String): Boolean {
        val current = find(id) ?: return false
        val oldTitle = current.title.trim()
        val newTitle = title.trim().ifBlank { current.title }
        if (newTitle == oldTitle) return true
        if ((autoCmds + oneTaps).any { it.id != id && it.title.trim().equals(newTitle, ignoreCase = true) }) {
            // Call targets are names; a duplicate would make the edit bind to the first match.
            editorNotice = "已有同名指令「$newTitle」，请换一个名称"
            return false
        }
        update(id) { it.copy(title = newTitle) }
        if (oldTitle.isNotEmpty()) rewriteCallTargets(oldTitle, newTitle)
        return true
    }

    private fun availableTitle(base: String, auto: Boolean): String {
        val used = (autoCmds + oneTaps).mapTo(mutableSetOf()) { it.title.trim().lowercase() }
        val clean = base.trim().ifBlank { if (auto) "未命名指令" else "未命名一键指令" }
        if (clean.lowercase() !in used) return clean
        var index = 2
        while (true) {
            val candidate = "$clean $index"
            if (candidate.lowercase() !in used) return candidate
            index++
        }
    }

    private fun callsTitle(command: Cmd, title: String): Boolean {
        fun walk(item: CommandItem): Boolean {
            val hit = item.typeId == "action.run_rule" && RunRuleParameter.fromDisplay(item.parameter).target.trim() == title
            return hit || item.children.any(::walk) || item.conditions.any(::walk) ||
                item.branches.any { branch -> branch.children.any(::walk) || branch.conditions.any(::walk) }
        }
        return command.actions.any(::walk)
    }

    /** Rename follows the title-based call edge so existing `action.run_rule` steps keep working. */
    private fun rewriteCallTargets(oldTitle: String, newTitle: String) {
        fun rewrite(item: CommandItem): CommandItem {
            val parameter = if (item.typeId == "action.run_rule") {
                val call = RunRuleParameter.fromDisplay(item.parameter)
                if (call.target.trim() == oldTitle) call.copy(target = newTitle).display() else item.parameter
            } else item.parameter
            return item.copy(
                parameter = parameter,
                children = item.children.map(::rewrite),
                conditions = item.conditions.map(::rewrite),
                branches = item.branches.map { branch ->
                    branch.copy(children = branch.children.map(::rewrite), conditions = branch.conditions.map(::rewrite))
                },
            )
        }
        for (index in autoCmds.indices) autoCmds[index] = autoCmds[index].copy(actions = autoCmds[index].actions.map(::rewrite))
        for (index in oneTaps.indices) oneTaps[index] = oneTaps[index].copy(actions = oneTaps[index].actions.map(::rewrite))
    }

    fun duplicate(id: Long): Long? {
        val src = find(id) ?: return null
        val l = listFor(src.auto)
        val i = l.indexOf(src)
        fun copied(items: List<CommandItem>): List<CommandItem> = items.map { item ->
            item.copy(
                id = newId(),
                conditions = copied(item.conditions),
                children = copied(item.children),
                branches = item.branches.map { branch ->
                    branch.copy(conditions = copied(branch.conditions), children = copied(branch.children))
                },
            )
        }
        val copy = src.copy(
            id = newId(), title = availableTitle("${src.title} 副本", src.auto), pinned = false, lastRun = "从未",
            triggers = copied(src.triggers), conditions = copied(src.conditions), actions = copied(src.actions),
        )
        l.add(i + 1, copy)
        val sourceRule = ruleIdFor(src.id)?.let { rid -> engineRules.firstOrNull { it.id == rid } }
        val copyRuleId = com.flowglass.engine.LegacyCommandMigration.uuidForLegacyId(copy.id)
        // Build the canonical rule from the copied command, so component ids match the new tree
        // instead of pointing at the source command's nodes.
        val built = snapshot().toRuleDocument().rules.firstOrNull { it.id == copyRuleId }
            ?: com.flowglass.engine.Rule(
                id = copyRuleId,
                name = copy.title,
                description = copy.desc,
                type = if (copy.auto) com.flowglass.engine.RuleType.AUTO else com.flowglass.engine.RuleType.MANUAL,
                enabled = copy.enabled,
                runMode = copy.runMode,
                triggerMatch = copy.triggerMatch,
                executionSide = copy.executionSide,
            )
        engineRules = engineRules.filterNot { it.id == copyRuleId } +
            built.copy(locals = sourceRule?.locals.orEmpty())
        if (engineUi.presentation[copyRuleId] == null) {
            engineUi = engineUi.copy(
                presentation = engineUi.presentation + (copyRuleId to presentationFor(copy)),
            )
        }
        return copy.id
    }

    fun delete(id: Long) {
        val src = find(id) ?: return
        val callers = (autoCmds + oneTaps).count { it.id != id && callsTitle(it, src.title.trim()) }
        if (callers > 0) {
            // Deleting a call target would leave dangling names that could later bind to a new
            // command with the same title. Make the dependency visible instead of guessing.
            editorNotice = "有 $callers 条指令正在调用「${src.title}」，请先修改这些调用"
            return
        }
        // Normalize the edited title before capturing the undo snapshot.
        if (editing == id) closeEditor(discardEmptyDraft = false)
        val l = listFor(src.auto)
        val i = l.indexOfFirst { it.id == id }
        val removed = l.removeAt(i)
        val ruleId = ruleIdFor(id)
        val removedRule = ruleId?.let { rid -> engineRules.firstOrNull { it.id == rid } }
        val removedPresentation = ruleId?.let { engineUi.presentation[it] }
        if (ruleId != null) {
            engineRules = engineRules.filterNot { it.id == ruleId }
            engineUi = engineUi.copy(presentation = engineUi.presentation - ruleId)
        }
        undo = UndoInfo(removed, i, engineRule = removedRule, presentation = removedPresentation)
    }

    fun undoDelete() {
        val u = undo ?: return
        val patch = u.patch
        if (patch != null) {
            update(u.cmd.id) { patch(it).withClearedGeneratedDescription() }
        } else if (u.restoreCommand) {
            update(u.cmd.id) { u.cmd }
        } else {
            val l = listFor(u.cmd.auto)
            l.add(u.index.coerceIn(0, l.size), u.cmd)
        }
        u.engineRule?.let { rule ->
            if (engineRules.none { it.id == rule.id }) engineRules = engineRules + rule
            u.presentation?.let { presentation ->
                engineUi = engineUi.copy(presentation = engineUi.presentation + (rule.id to presentation))
            }
        }
        undo = null
    }

    fun create(auto: Boolean): Cmd {
        val c = Cmd(newId(), auto, if (auto) Ic.Bolt else Ic.Tap,
            availableTitle("", auto),
            "",
            actions = emptyList(), enabled = !auto, descriptionEdited = false)
        listFor(auto).add(0, c)
        newCommandId = c.id
        // A command created in this process is a live document entry from this moment, not only
        // after the next load. Materialize the same canonical rule/presentation the mapper would
        // create, so local-variable add/edit and a run's write-back have an owner before the first
        // save. This never resurrects a deleted command: create() only runs for a new live entry.
        ensureEngineRule(c)
        return c
    }

    fun execute(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String = "手动执行",
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
    ): kotlinx.coroutines.Job? {
        if (activeExecutionCount(cmd.id) > 0) return null
        return launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames)
    }

    /** Trigger-host entry point; queue policy is owned by TriggerDispatcher. */
    fun executeWithPolicy(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?>,
        mode: com.flowglass.engine.RunMode,
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
    ): kotlinx.coroutines.Job? {
        val active = activeExecutionCount(cmd.id)
        return when (mode) {
            com.flowglass.engine.RunMode.DROP -> if (active > 0) null
                else launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames, traceId = traceId)
            com.flowglass.engine.RunMode.QUEUE -> if (active > 0) null
                else launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames, traceId = traceId)
            com.flowglass.engine.RunMode.RESTART -> {
                if (active > 0) cancelExecution(cmd.id)
                launchExecution(cmd, scope, reason, variables, allowParallel = false, readOnlyNames = readOnlyNames, traceId = traceId)
            }
            com.flowglass.engine.RunMode.PARALLEL -> if (active >= 3) null
                else launchExecution(cmd, scope, reason, variables, allowParallel = true, readOnlyNames = readOnlyNames, traceId = traceId)
        }
    }

    private fun launchExecution(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?>,
        allowParallel: Boolean = false,
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
    ): kotlinx.coroutines.Job {
        val engine = executionEngine
        val token = Any()
        val epoch = documentEpoch
        executionTokens.getOrPut(cmd.id) { mutableSetOf() }.add(token)
        executionMessages.remove(cmd.id)
        executing[cmd.id] = 1
        val job = com.flowglass.demo.system.exec.ExecutionRuntime.scope.launch {
            try {
                val result = try {
                    engine?.run(cmd, reason, variables, allowParallel, readOnlyNames, traceId) ?: com.flowglass.demo.system.exec.RunResult(
                        cmd.id, reason, listOf(com.flowglass.demo.system.exec.StepResult(
                            cmd.id, "执行环境检查", com.flowglass.demo.system.exec.StepStatus.FAILURE,
                            "执行环境未就绪", 0)), 0)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    internalFailure(cmd.id, reason, failure)
                }
                if (result.ignored) return@launch
                if (epoch != documentEpoch) return@launch
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    if (epoch != documentEpoch) return@withContext
                    executionMessages[cmd.id] = result.detail
                    executing[cmd.id] = if (result.ok) 2 else 3
                    val t = now()
                    update(cmd.id) { it.copy(lastRun = t) }
                    logs.add(0, RunLog(newId(), cmd.title, reason, t, result.ok, cmd.ic, result.detail, result.steps.toList(),
                        at = nowEpochMs(), durationMs = result.durationMs))
                    if (logs.size > 50) logs.removeAt(logs.lastIndex)
                }
                delay(if (result.ok) 1600 else 2000)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (epoch != documentEpoch) return@launch
                kotlinx.coroutines.withContext(
                    kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.Main.immediate,
                ) {
                    if (epoch == documentEpoch) recordInternalFailure(cmd, reason, failure)
                }
                delay(2000)
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.Main.immediate) {
                    val tokens = executionTokens[cmd.id]
                    tokens?.remove(token)
                    if (tokens?.isEmpty() != false) {
                        executionTokens.remove(cmd.id)
                        executing.remove(cmd.id)
                        executionMessages.remove(cmd.id)
                    }
                }
            }
        }
        executionJobs.getOrPut(cmd.id) { mutableListOf() }.add(job)
        job.invokeOnCompletion {
            executionJobs[cmd.id]?.remove(job)
            if (executionJobs[cmd.id]?.isEmpty() == true) executionJobs.remove(cmd.id)
        }
        return job
    }

    /** A condition/support failure is visible in the same list but never counts as an execution. */
    fun recordSkippedRun(cmdId: Long, reason: String, detail: String) {
        val cmd = find(cmdId) ?: return
        val time = now()
        logs.add(0, RunLog(newId(), cmd.title, reason, time, false, cmd.ic, detail,
            emptyList(), skipped = true, at = nowEpochMs()))
        if (logs.size > 50) logs.removeAt(logs.lastIndex)
    }

    /** A trigger that could not start its background host; a real failure, not a condition skip. */
    fun recordTriggerFailure(cmdId: Long, reason: String, detail: String) {
        val cmd = find(cmdId) ?: return
        val time = now()
        update(cmdId) { it.copy(lastRun = time) }
        logs.add(0, RunLog(newId(), cmd.title, reason, time, false, cmd.ic, detail, at = nowEpochMs()))
        if (logs.size > 50) logs.removeAt(logs.lastIndex)
    }

    private fun internalFailure(cmdId: Long, reason: String, failure: Throwable): com.flowglass.demo.system.exec.RunResult {
        val detail = internalErrorDetail(failure)
        return com.flowglass.demo.system.exec.RunResult(
            cmdId, reason,
            listOf(com.flowglass.demo.system.exec.StepResult(
                cmdId, "执行", com.flowglass.demo.system.exec.StepStatus.FAILURE, detail, 0)),
            0,
        )
    }

    private fun recordInternalFailure(cmd: Cmd, reason: String, failure: Throwable) {
        val detail = internalErrorDetail(failure)
        executionMessages[cmd.id] = detail
        executing[cmd.id] = 3
        val time = now()
        update(cmd.id) { it.copy(lastRun = time) }
        logs.add(0, RunLog(newId(), cmd.title, reason, time, false, cmd.ic, detail,
            listOf(com.flowglass.demo.system.exec.StepResult(
                cmd.id, "执行", com.flowglass.demo.system.exec.StepStatus.FAILURE, detail, 0)),
            at = nowEpochMs()))
        if (logs.size > 50) logs.removeAt(logs.lastIndex)
    }
}

private fun internalErrorDetail(failure: Throwable): String {
    val name = failure.javaClass.simpleName.ifBlank { failure.javaClass.name }
    val message = failure.message?.takeIf { it.isNotBlank() } ?: "无消息"
    return "内部错误：$name: $message"
}

private val variableTokenScopes = setOf("rule", "global", "run", "event")

/** Edit only the meaning-bearing fields; don't reformat compact enums or touch unrelated values. */
private fun renameSetVariableParameter(
    parameter: String,
    renameTarget: (String) -> String,
    resolve: (String) -> String?,
): String {
    fun renameValue(value: String) = rewriteVariableTokens(value, resolve)
    rewriteJsonStrings(parameter, mapOf("name" to renameTarget, "value" to ::renameValue))?.let { return it }
    val fields = parameter.split('|').toMutableList()
    if (fields.size != 3 && fields.size != 6) return parameter
    // Both legacy name|op|value and current name|type|value|op|scope|retain use these indices.
    fields[0] = renameTarget(fields[0])
    fields[2] = renameValue(fields[2])
    return fields.joinToString("|")
}

private fun rewriteJsonStrings(parameter: String, fields: Map<String, (String) -> String>): String? {
    if (!parameter.trimStart().startsWith('{')) return null
    val json = runCatching { Json.parseToJsonElement(parameter) as? JsonObject }.getOrNull() ?: return null
    if (!json.containsKey(fields.keys.first())) return null
    var updated = json.toMap()
    for ((key, transform) in fields) {
        val value = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        val next = transform(value)
        if (next != value) updated = updated + (key to JsonPrimitive(next))
    }
    return if (updated == json) parameter else JsonObject(updated).toString()
}

private enum class RenameTokenMode { PLAIN, JAVASCRIPT, SHELL }
private enum class RenameJsState { CODE, SINGLE, DOUBLE, COMMENT, BLOCK_COMMENT, TEMPLATE }
private data class RenameHeredoc(val delimiter: String, val stripTabs: Boolean, val quoted: Boolean)
private val renameHeredoc = Regex("""<<(-)?[ \t]*(?:'([^'\n]+)'|"([^"\n]+)"|([^\s;|&()<>]+))""")
private data class ScriptNameEdit(val start: Int, val end: Int, val source: String)
private val jsVariableApis = setOf("get", "set")
private val jsDynamicBindings = setOf("eval", "Function", "globalThis", "__parent__", "__proto__", "constructor", "Packages", "java", "context")

/** Syntax only: use Rhino's AST, never evaluate the script during a rename. */
private fun rewriteJavaScriptVariableNames(
    source: String,
    resolve: (String) -> String?,
    rename: (String) -> String,
    onUnresolved: () -> Unit,
): String {
    fun parse(code: String) = runCatching {
        RhinoParser(CompilerEnvirons().apply { languageVersion = RhinoContext.VERSION_ES6 }).parse(code, "rename.js", 1)
    }.getOrNull()
    val root = if (source.length > 64 * 1024) null else parse(source) ?: parse(
        rewriteVariableTokens(source, resolve, RenameTokenMode.JAVASCRIPT, maskJavaScriptTokens = true),
    )
    if (root == null) {
        onUnresolved()
        return rewriteVariableTokens(source, resolve, RenameTokenMode.JAVASCRIPT)
    }
    val calls = mutableListOf<FunctionCall>()
    val shadowed = mutableSetOf<String>()
    val edits = mutableMapOf<Int, ScriptNameEdit>()
    var dynamic = false
    root.visit { node ->
        when (node) {
            is WithStatement -> dynamic = true
            is RegExpLiteral -> {
                val start = node.absolutePosition
                val end = start + node.length
                if (start >= 0 && end <= source.length) edits[start] = ScriptNameEdit(start, end, source.substring(start, end))
            }
            is Name -> {
                val parent = node.parent
                val direct = parent is FunctionCall && parent !is NewExpression &&
                    parent.target === node && !parent.isOptionalCall
                val property = (parent is PropertyGet && parent.property === node) ||
                    (parent is ObjectProperty && parent.key === node)
                if (node.identifier in jsDynamicBindings) dynamic = true
                if (node.identifier in jsVariableApis && !property) {
                    if (direct) calls += parent as FunctionCall else shadowed += node.identifier
                }
            }
        }
        if (node.type == RhinoToken.THIS) dynamic = true
        true
    }
    if (dynamic || shadowed.isNotEmpty()) onUnresolved()
    for (call in calls) {
        val name = (call.target as Name).identifier
        if (dynamic || name in shadowed) continue
        val literal = call.arguments.firstOrNull() as? StringLiteral
        if (literal == null) {
            onUnresolved()
            continue
        }
        val start = literal.absolutePosition
        val end = start + literal.length
        val quote = literal.quoteCharacter
        if (start < 0 || end > source.length || source.substring(start, end) != "$quote${literal.value}$quote") {
            onUnresolved() // Leave escapes and any position not mapped to the original text alone.
            continue
        }
        val next = rename(literal.value)
        if (next != literal.value) edits[start] = ScriptNameEdit(start, end, "$quote$next$quote")
    }
    return rewriteVariableTokens(source, resolve, RenameTokenMode.JAVASCRIPT, edits = edits)
}

private val javaVariableApis = setOf("getVariable", "setVariable", "clearVariable")
private val javaDynamicBindings = setOf("this", "super", "global", "eval", "source", "namespace", "bsh", "getClass")
private val scriptLineBreak = Regex("\r\n?|\n")

/** BeanShell's own lexer locates literals without treating comments or arbitrary strings as code. */
private fun rewriteJavaHostVariableNames(
    source: String,
    rename: (String, Boolean) -> String,
    isUncertainRead: (String) -> Boolean,
    onUnresolved: () -> Unit,
): String {
    if (source.length > 64 * 1024 || "\\u" in source) {
        onUnresolved()
        return source
    }
    val tokens = runCatching {
        // A tab has an expanded column in JavaCharStream; lex equal-length spaces for offsets.
        val lexer = bsh.ParserTokenManager(bsh.JavaCharStream(source.replace('\t', ' ').reader()))
        generateSequence { lexer.nextToken }.takeWhile { it.kind != bsh.ParserConstants.EOF }
            .filterNot { it.kind == bsh.ParserConstants.FORMAL_COMMENT }.toList()
    }.getOrNull()
    if (tokens == null || tokens.any { it.image in javaDynamicBindings }) {
        onUnresolved()
        return source
    }
    val lines = listOf(0) + scriptLineBreak.findAll(source).map { it.range.last + 1 }.toList()
    val edits = mutableListOf<ScriptNameEdit>()
    for (i in tokens.indices) {
        if (tokens[i].image != "host") continue
        fun token(offset: Int) = tokens.getOrNull(i + offset)?.image
        if (token(-1) == "." || token(1) != "." || token(3) != "(") {
            onUnresolved() // `host` may be reassigned, shadowed or aliased.
            return source
        }
        val method = token(2)
        if (method !in javaVariableApis) continue
        val literal = tokens.getOrNull(i + 4)
        if (literal?.kind != bsh.ParserConstants.STRING_LITERAL ||
            token(5) != if (method == "setVariable") "," else ")") {
            onUnresolved()
            continue
        }
        val start = lines[literal.beginLine - 1] + literal.beginColumn - 1
        val end = start + literal.image.length
        val name = literal.image.removeSurrounding("\"")
        if ('\\' in name || start < 0 || end > source.length || source.substring(start, end) != literal.image) {
            onUnresolved()
            continue
        }
        val read = method == "getVariable"
        // BeanShell reads the exact key in its snapshot or staged writes. Only the writes are
        // cleaned by RunScopes after this action. Do not split a possibly paired staged read/write.
        if (read && isUncertainRead(name)) {
            onUnresolved()
            return source
        }
        val next = rename(name, read)
        if (next != name) edits += ScriptNameEdit(start, end, "\"$next\"")
    }
    return if (edits.isEmpty()) source else StringBuilder(source).apply {
        edits.asReversed().forEach { replace(it.start, it.end, it.source) }
    }.toString()
}

/** Find a token's closing brace without searching through arbitrary surrounding text. */
private fun variableNameEnd(text: String, start: Int): Int? {
    var end = start
    while (end < text.length) {
        val c = text[end]
        if (c == '}') break
        if (!c.isLetterOrDigit() && c != '_' && c != '-' && c != '.') return null
        end++
    }
    if (end == start || end == text.length) return null
    val name = text.substring(start, end)
    if (VariableName.isValid(name)) return end
    val dot = name.indexOf('.')
    return end.takeIf { dot > 0 && name.substring(0, dot) in variableTokenScopes &&
        VariableName.isValid(name.substring(dot + 1)) }
}

/**
 * Like the runtime scanners, only rename FlowGlass reads, leaving escaped and language-native
 * text in place. Unlike expansion this preserves the original spelling and all literal braces.
 */
private fun rewriteVariableTokens(
    text: String,
    resolve: (String) -> String?,
    mode: RenameTokenMode = RenameTokenMode.PLAIN,
    maskJavaScriptTokens: Boolean = false,
    edits: Map<Int, ScriptNameEdit> = emptyMap(),
): String {
    if ('{' !in text && edits.isEmpty()) return text
    val out = StringBuilder(text.length)
    var index = 0
    var js = RenameJsState.CODE
    val expressions = ArrayDeque<Int>()
    var shellQuote: Char? = null
    var heredoc: RenameHeredoc? = null
    val shellQuotes = ArrayDeque<Char?>()
    var parenDepth = 0
    var backtick = false

    fun copy(count: Int) {
        val end = minOf(text.length, index + count)
        out.append(text, index, end)
        index = end
    }
    while (index < text.length) {
        val edit = edits[index]
        if (edit != null && js == RenameJsState.CODE) {
            out.append(edit.source)
            index = edit.end
            continue
        }
        val c = text[index]
        val next = text.getOrNull(index + 1)
        if (mode == RenameTokenMode.JAVASCRIPT) {
            when (js) {
                RenameJsState.SINGLE, RenameJsState.DOUBLE -> {
                    if (c == '\\') { copy(2); continue }
                    if (c == (if (js == RenameJsState.SINGLE) '\'' else '"')) js = RenameJsState.CODE
                    copy(1)
                    continue
                }
                RenameJsState.COMMENT -> {
                    if (c == '\n') js = RenameJsState.CODE
                    copy(1)
                    continue
                }
                RenameJsState.BLOCK_COMMENT -> {
                    if (c == '*' && next == '/') { js = RenameJsState.CODE; copy(2) } else copy(1)
                    continue
                }
                RenameJsState.TEMPLATE -> {
                    when {
                        c == '\\' -> copy(2)
                        c == '`' -> { js = RenameJsState.CODE; copy(1) }
                        c == '$' && next == '{' -> { expressions.addLast(1); js = RenameJsState.CODE; copy(2) }
                        else -> copy(1)
                    }
                    continue
                }
                RenameJsState.CODE -> when {
                    c == '/' && next == '/' -> { js = RenameJsState.COMMENT; copy(2); continue }
                    c == '/' && next == '*' -> { js = RenameJsState.BLOCK_COMMENT; copy(2); continue }
                    c == '\'' -> { js = RenameJsState.SINGLE; copy(1); continue }
                    c == '"' -> { js = RenameJsState.DOUBLE; copy(1); continue }
                    c == '`' -> { js = RenameJsState.TEMPLATE; copy(1); continue }
                    else -> Unit
                }
            }
        }
        if (c == '{' && next == '{') {
            val end = variableNameEnd(text, index + 2)
            if (end != null && text.getOrNull(end + 1) == '}') {
                copy(end + 2 - index)
                continue
            }
        }
        val start = when {
            c == '%' && next == '{' -> index + 2
            c == '{' && next != '{' && text.getOrNull(index - 1) != '$' -> index + 1
            else -> null
        }
        val end = start?.let { variableNameEnd(text, it) }
        if (start != null && end != null) {
            if (maskJavaScriptTokens) {
                out.append('x').append(" ".repeat(end - index))
                index = end + 1
                continue
            }
            val replacement = resolve(text.substring(start, end))
            if (replacement == null) copy(end + 1 - index)
            else { out.append(text, index, start).append(replacement).append('}'); index = end + 1 }
            continue
        }
        if (mode == RenameTokenMode.JAVASCRIPT && expressions.isNotEmpty()) {
            if (c == '{') expressions.addLast(expressions.removeLast() + 1)
            if (c == '}') {
                val depth = expressions.removeLast() - 1
                if (depth == 0) js = RenameJsState.TEMPLATE else expressions.addLast(depth)
            }
        }
        if (mode == RenameTokenMode.SHELL) {
            if (shellQuote == null && c == '<' && next == '<' &&
                (index == 0 || text[index - 1].isWhitespace() || text[index - 1] in ";|&()")) {
                val match = renameHeredoc.matchAt(text, index)
                if (match != null) {
                    val quoted = match.groups[2]?.value ?: match.groups[3]?.value
                    val delimiter = quoted ?: match.groups[4]?.value?.takeUnless { it.first() in "'\"" }
                    if (delimiter != null) {
                        heredoc = RenameHeredoc(delimiter, match.groups[1] != null, quoted != null)
                        copy(match.value.length)
                        continue
                    }
                }
            }
            val pending = heredoc
            if (shellQuote == null && c == '\n' && pending != null) {
                copy(1)
                while (index < text.length) {
                    val lineEnd = text.indexOf('\n', index).let { if (it < 0) text.length else it }
                    val line = text.substring(index, lineEnd)
                    if ((if (pending.stripTabs) line.trimStart('\t') else line) == pending.delimiter) {
                        copy(lineEnd + 1 - index)
                        break
                    }
                    if (pending.quoted) copy(lineEnd + 1 - index) else {
                        out.append(rewriteVariableTokens(line, resolve))
                        index = lineEnd
                        if (index < text.length) copy(1)
                    }
                }
                heredoc = null
                continue
            }
            if (shellQuote != '\'') {
                if (!backtick && c == '$' && next == '(') {
                    shellQuotes.addLast(shellQuote)
                    shellQuote = null
                    parenDepth++
                    copy(2)
                    continue
                }
                if (c == '`') {
                    if (backtick) shellQuote = shellQuotes.removeLast() else {
                        shellQuotes.addLast(shellQuote)
                        shellQuote = null
                    }
                    backtick = !backtick
                    copy(1)
                    continue
                }
                if (parenDepth > 0 && shellQuote == null) {
                    if (c == '(') parenDepth++
                    if (c == ')' && --parenDepth == 0) shellQuote = shellQuotes.removeLast()
                }
                if (c == '\\') { copy(2); continue }
            }
            if (c == shellQuote) shellQuote = null
            else if (shellQuote == null && c in "'\"") shellQuote = c
        }
        copy(1)
    }
    return out.toString()
}
