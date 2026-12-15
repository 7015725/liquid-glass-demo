package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.OutputBinding

/**
 * Whether opening the shared component page gives the user anything to edit.
 *
 * Parameterless triggers and conditions only own output variables, and outputs have their own
 * row-level entry, so their page would be empty. Parameterless actions keep the page because it
 * still hosts 「移动到…」.
 */
internal fun hasParameterPage(meta: ComponentMeta, section: CommandSection): Boolean =
    section == CommandSection.ACTIONS || meta.params.isNotEmpty()

/**
 * Owns the open command editor session, component parameter draft lifecycle,
 * and output variable binding/reference rewrites.
 * Must be instantiated synchronously during [AppState] construction on the main thread.
 */
internal class EditorSessionController(
    private val doc: AppDocumentState,
    private val tree: CommandTreeEditor,
    private val availableTitle: (String, Boolean) -> String,
    private val rewriteCallTargets: (String, String) -> Unit,
    private val onCommandUpdated: (Cmd) -> Unit = {},
) {
    var editing by mutableStateOf<Long?>(null)
    val blockNavigator = EditorBlockNavigator { editing?.let(doc::find) }

    /** The single command created by the current editor session, if it is still a blank draft. */
    private var newCommandId: Long? = null
    /** Snapshot taken when opening an existing command to detect real edits on close. */
    private var openedSnapshot: Cmd? = null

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
        set(value) {
            componentEditSession = value?.let { ComponentEditSession(it) }
        }

    val componentRawParameters: MultiParameterDraft?
        get() = componentEditSession?.rawParameters

    /** The authorization detour belongs to the open (in-memory only) editor session. */
    var componentAuthorizationPage: Int?
        get() = componentEditSession?.authorizationPage
        set(value) {
            componentEditSession = componentEditSession?.copy(authorizationPage = value)
        }

    /** 指令编辑页里正在配置输出变量的动作 id；null 表示未打开。 */
    var outputItemId by mutableStateOf<Long?>(null)

    private val outputTokenPattern = Regex("""(?<![{$])\{([^{}]+)\}(?!\})""")

    fun markNewCommand(id: Long) {
        newCommandId = id
    }

    fun closeForDeletion(id: Long) {
        if (editing == id) closeEditor(discardEmptyDraft = false)
    }

    fun openEditor(id: Long) {
        val current = doc.find(id) ?: return
        if (id != newCommandId) newCommandId = null
        openedSnapshot = if (id == newCommandId) null else current
        editing = id
        editorTitleDraft = null
        blockNavigator.reset()
    }

    fun closeEditor() = closeEditor(discardEmptyDraft = true)

    fun closeEditor(discardEmptyDraft: Boolean) {
        val id = editing
        val cmd = id?.let(doc::find)
        val before = openedSnapshot
        openedSnapshot = null
        if (discardEmptyDraft && cmd != null && id == newCommandId && cmd.hasNoContent()) {
            doc.listFor(cmd.auto).removeAll { it.id == cmd.id }
            doc.ruleIdFor(cmd.id)?.let { ruleId ->
                doc.engineRules = doc.engineRules.filterNot { it.id == ruleId }
                doc.engineUi = doc.engineUi.copy(presentation = doc.engineUi.presentation - ruleId)
            }
        } else if (id != null) {
            doc.update(id) { current ->
                if (current.title.isBlank()) current.copy(title = availableTitle("", current.auto)) else current
            }
            val after = doc.find(id)
            if (discardEmptyDraft && before != null && after != null && after.auto && after != before) {
                onCommandUpdated(after)
            }
        }
        newCommandId = null
        editing = null
        editorTitleDraft = null
        blockNavigator.reset()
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
        val current = doc.find(id) ?: return
        // Keep the raw text even when it is blank: the field must be clearable while the user
        // types a replacement. Only a non-blank title is written back to the command.
        editorTitleDraft = text
        val title = text.trim()
        if (title.isEmpty()) return
        if (title == current.title) return
        if (doc.allCommands().any { it.id != id && it.title.trim().equals(title, ignoreCase = true) }) {
            doc.editorNotice = "已有同名指令「$title」，请换一个名称"
            return
        }
        doc.update(id) { it.copy(title = title) }
        rewriteCallTargets(current.title.trim(), title)
    }

    fun clearTitleDraft() {
        editorTitleDraft = null
    }

    fun setDescription(id: Long, text: String) = doc.update(id) { it.copy(desc = text, descriptionEdited = true) }

    fun setIcon(id: Long, ic: Ic) = doc.update(id) { it.copy(ic = ic, iconId = null) }

    fun setIconId(id: Long, iconId: String?) = doc.update(id) { it.copy(iconId = iconId) }

    /** Opens the shared parameter page for an existing component without touching the command yet. */
    fun openComponentEditor(
        cmdId: Long,
        section: CommandSection,
        item: CommandItem,
        parentId: Long? = null,
        branch: Int? = null,
        customCommit: ((CommandItem) -> Unit)? = null,
    ): Boolean {
        val meta = item.typeId?.let { BuiltInComponents.registry().find(it) }
        if (customCommit == null && meta?.block in EditorBlockNavigator.BlockPageKinds) {
            blockNavigator.openBlock(item.id)
            return false
        }
        if (meta == null) {
            doc.editorNotice = "未知组件"
            return false
        }
        // Parameterless triggers/conditions have no page of their own; opening one would only
        // show an empty top bar. Outputs stay reachable from the row's output button.
        if (customCommit == null && !hasParameterPage(meta, section)) return false
        componentDraft = ComponentDraft(cmdId, section, item, item.copy(), parentId, branch, customCommit = customCommit)
        if (customCommit == null && section == CommandSection.ACTIONS) {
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
        insertAfterId: Long? = null,
        customCommit: ((CommandItem) -> Unit)? = null,
    ): ComponentDraft {
        val item = tree.newCommandItem(cmdId, option)
        val draft = ComponentDraft(
            cmdId, section, item, original = null, parentId = parentId, branch = branch,
            category = option.category, insertAfterId = insertAfterId, customCommit = customCommit,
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
    fun updateComponentOutputs(outputs: List<OutputBinding>) {
        val draft = componentDraft ?: return
        updateComponentDraft(draft.item.copy(outputs = outputs))
    }

    /** Block pages edit a saved item directly, not a draft. */
    fun updateBlockOutputs(cmdId: Long, itemId: Long, outputs: List<OutputBinding>) {
        val old = doc.find(cmdId)?.actions?.findItem(itemId)?.outputs.orEmpty()
        rewriteOutputReferences(cmdId, outputRenames(old, outputs))
        tree.editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(outputs = outputs) } }
    }

    /** 输出变量页写回：动作和触发器都能改；条件没有输出，不会走到这里。 */
    fun updateItemOutputs(
        cmdId: Long,
        section: CommandSection,
        itemId: Long,
        outputs: List<OutputBinding>,
    ) {
        val old = doc.find(cmdId)?.items(section)?.findItem(itemId)?.outputs.orEmpty()
        rewriteOutputReferences(cmdId, outputRenames(old, outputs))
        if (section == CommandSection.ACTIONS) {
            tree.editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(outputs = outputs) } }
        } else {
            tree.editItems(cmdId, section) { items -> items.updateItem(itemId) { it.copy(outputs = outputs) } }
        }
    }

    /**
     * Output names are per command, so renaming one has to follow every `{旧名}` written in
     * that command. `{{旧名}}` (escaped literal) and `{global.旧名}` stay untouched.
     */
    private fun outputRenames(
        old: List<OutputBinding>,
        new: List<OutputBinding>,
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
        doc.update(cmdId) { command ->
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
                    caseValue = rewrite(branch.caseValue),
                )
            },
        )
    }

    /** Adds a component without opening the parameter page (blocks and parameterless items). */
    fun addComponentDirect(
        cmdId: Long,
        section: CommandSection,
        option: CommandOption,
        parentId: Long? = null,
        branch: Int? = null,
        insertAfterId: Long? = null,
    ): Long {
        val item = tree.newCommandItem(cmdId, option)
        insertDraftItem(
            ComponentDraft(
                cmdId, section, item, original = null, parentId = parentId, branch = branch,
                category = option.category, insertAfterId = insertAfterId,
            ),
        )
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
        val customCommit = draft.customCommit
        if (customCommit != null) {
            customCommit(draft.item)
        } else {
            val renames = outputRenames(draft.original?.outputs.orEmpty(), draft.item.outputs)
            if (renames.isNotEmpty()) {
                // Discard-safe: references move only when the draft is committed, not on 保存输出.
                rewriteOutputReferences(draft.cmdId, renames)
                draft = draft.copy(item = draft.item.withRenamedOutputs(renames))
            }
            if (draft.isNew) insertDraftItem(draft) else replaceDraftItem(draft)
        }
        componentDraft = null
        actionEditing = null
        actionEditingCmd = null
        return true
    }

    private fun List<CommandItem>.insertAfterOrAppend(afterId: Long?, item: CommandItem): List<CommandItem> {
        if (afterId == null) return this + item
        val index = indexOfFirst { it.id == afterId }
        if (index < 0) return this + item
        return toMutableList().apply { add(index + 1, item) }
    }

    private fun insertDraftItem(draft: ComponentDraft) {
        val item = draft.item
        val afterId = draft.insertAfterId
        when (draft.section) {
            CommandSection.TRIGGERS -> {
                tree.editItems(draft.cmdId, draft.section) { it.insertAfterOrAppend(afterId, item) }
                draft.category?.let { category ->
                    doc.update(draft.cmdId) { command ->
                        if (command.auto && command.triggers.size == 1) command.copy(category = category) else command
                    }
                }
            }
            CommandSection.CONDITIONS -> if (draft.parentId == null) {
                tree.editItems(draft.cmdId, draft.section) { it.insertAfterOrAppend(afterId, item) }
            } else {
                tree.editActions(draft.cmdId) { items ->
                    items.updateItem(draft.parentId) { parent ->
                        if (draft.branch == null) {
                            parent.copy(conditions = parent.conditions.insertAfterOrAppend(afterId, item))
                        } else {
                            parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                                if (index == draft.branch) {
                                    branch.copy(conditions = branch.conditions.insertAfterOrAppend(afterId, item))
                                } else branch
                            })
                        }
                    }
                }
            }
            CommandSection.ACTIONS -> if (draft.parentId == null) {
                tree.editActions(draft.cmdId) { it.insertAfterOrAppend(afterId, item) }
            } else {
                tree.editActions(draft.cmdId) { items ->
                    items.updateItem(draft.parentId) { parent ->
                        if (draft.branch == null) {
                            parent.copy(children = parent.children.insertAfterOrAppend(afterId, item))
                        } else {
                            parent.copy(branches = parent.branches.mapIndexed { index, branch ->
                                if (index == draft.branch) {
                                    branch.copy(children = branch.children.insertAfterOrAppend(afterId, item))
                                } else branch
                            })
                        }
                    }
                }
            }
        }
    }

    private fun replaceDraftItem(draft: ComponentDraft) {
        if (draft.section == CommandSection.ACTIONS || draft.parentId != null) {
            tree.editActions(draft.cmdId) { items -> items.updateItem(draft.item.id) { draft.item } }
        } else {
            tree.editItems(draft.cmdId, draft.section) { items -> items.updateItem(draft.item.id) { draft.item } }
        }
    }
}
