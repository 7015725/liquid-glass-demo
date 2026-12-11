package com.flowglass.demo.ui

import com.flowglass.engine.BlockKind
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.BuiltInVariables
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.OnError
import com.flowglass.engine.OutputCatalog

/**
 * Owns trigger/condition/action tree structural mutations, drag/move operations,
 * and step-level undo snapshots.
 */
internal class CommandTreeEditor(
    private val doc: AppDocumentState,
    private val variables: VariableStoreController,
) {
    fun editActions(cmdId: Long, change: (List<CommandItem>) -> List<CommandItem>) =
        doc.update(cmdId) { cmd ->
            cmd.copy(actions = change(cmd.actions)).let { updated ->
                if (updated.descriptionEdited) updated else updated.copy(desc = "")
            }
        }

    fun editItems(id: Long, section: CommandSection, change: (List<CommandItem>) -> List<CommandItem>) =
        doc.update(id) { cmd ->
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

    fun hasOutputPage(meta: ComponentMeta): Boolean =
        meta.kind != ComponentKind.CONDITION && OutputCatalog.allOutputs(meta).isNotEmpty()

    private fun commandOutputNames(cmdId: Long): MutableSet<String> {
        val names = linkedSetOf<String>()
        names += BuiltInVariables.all.map { it.name }
        val cmd = doc.find(cmdId) ?: return names
        names += variables.localsOf(cmdId).map { it.name }
        names += doc.engineGlobals.keys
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

    fun newCommandItem(cmdId: Long, option: CommandOption): CommandItem {
        val meta = option.typeId?.let { BuiltInComponents.registry().find(it) }
        val outputs = if (meta != null && hasOutputPage(meta)) {
            OutputCatalog.bindingsForNew(meta, commandOutputNames(cmdId))
        } else emptyList()
        return CommandItem(newId(), option.name, option.defaultParameter, option.ic, option.typeId, outputs = outputs)
    }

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
    @Suppress("UNUSED_PARAMETER")
    fun addBranch(cmdId: Long, parentId: Long, withCondition: Boolean) = editActions(cmdId) { items ->
        items.updateItem(parentId) { parent ->
            val branch = CommandBranch()
            parent.copy(branches = parent.branches + branch)
        }
    }

    /** Appends a switch case branch with an optional match value (blank = default branch). */
    fun addCaseBranch(cmdId: Long, parentId: Long, caseValue: String = "") = editActions(cmdId) { items ->
        items.updateItem(parentId) { parent ->
            parent.copy(branches = parent.branches + CommandBranch(caseValue = caseValue))
        }
    }

    fun setBranchCaseValue(cmdId: Long, parentId: Long, branch: Int, caseValue: String) =
        editActions(cmdId) { items ->
            items.updateItem(parentId) { parent ->
                parent.copy(branches = parent.branches.mapIndexed { index, b ->
                    if (index == branch) b.copy(caseValue = caseValue) else b
                })
            }
        }

    fun setItemEnabled(cmdId: Long, itemId: Long, enabled: Boolean) =
        editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(enabled = enabled) } }

    fun removeBranch(cmdId: Long, parentId: Long, branch: Int) = editActions(cmdId) { items ->
        items.updateItem(parentId) { parent ->
            parent.copy(branches = parent.branches.filterIndexed { index, _ -> index != branch })
        }
    }

    fun addItem(cmdId: Long, section: CommandSection, option: CommandOption) {
        editItems(cmdId, section) { it + newCommandItem(cmdId, option) }
        if (section == CommandSection.TRIGGERS) doc.update(cmdId) {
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

    fun setItemOnError(cmdId: Long, section: CommandSection, itemId: Long, onError: OnError) =
        editItems(cmdId, section) { items -> items.updateItem(itemId) { it.copy(onError = onError) } }

    fun setItemParameter(cmdId: Long, section: CommandSection, itemId: Long, text: String) {
        // One-tap rules have no top-level condition list; block conditions still live in actions.
        val nestedCondition = section == CommandSection.CONDITIONS &&
            doc.find(cmdId)?.actions?.findItem(itemId) != null
        if (nestedCondition) {
            editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(parameter = text) } }
        } else {
            editItems(cmdId, section) { items -> items.updateItem(itemId) { it.copy(parameter = text) } }
        }
    }

    fun toggleCollapsed(cmdId: Long, itemId: Long) =
        editActions(cmdId) { items -> items.updateItem(itemId) { it.copy(collapsed = !it.collapsed) } }

    fun moveItem(cmdId: Long, section: CommandSection, itemId: Long, delta: Int) =
        editItems(cmdId, section) { items -> items.moveItem(itemId, delta) }

    /** Commits a long-press reorder in one write instead of one write per drag delta. */
    fun moveItemTo(cmdId: Long, section: CommandSection, itemId: Long, newIndex: Int) =
        editItems(cmdId, section) { items -> items.moveItemTo(itemId, newIndex) }

    private fun canHost(item: CommandItem): Boolean {
        val block = item.typeId?.let { BuiltInComponents.registry().find(it)?.block }
        return block == BlockKind.IF ||
            block == BlockKind.LOOP ||
            block == BlockKind.FOREACH ||
            block == BlockKind.SWITCH
    }

    fun moveIntoPreviousBlock(cmdId: Long, itemId: Long) =
        editItems(cmdId, CommandSection.ACTIONS) { items -> items.moveIntoPreviousBlock(itemId, ::canHost) }

    fun moveOutOfBlock(cmdId: Long, itemId: Long) =
        editItems(cmdId, CommandSection.ACTIONS) { items -> items.moveOutOfBlock(itemId) }

    fun canMoveIntoPreviousBlock(cmdId: Long, itemId: Long): Boolean =
        doc.find(cmdId)?.actions?.canMoveIntoPreviousBlock(itemId, ::canHost) == true

    fun removeItem(cmdId: Long, section: CommandSection, itemId: Long) =
        editItems(cmdId, section) { items -> items.removeItem(itemId) }

    /** Deletes a trigger or a top-level condition and keeps the command for the undo bar. */
    fun removeItemWithUndo(cmdId: Long, section: CommandSection, itemId: Long) {
        if (section == CommandSection.ACTIONS) {
            removeActionItemWithUndo(cmdId, itemId)
            return
        }
        val before = doc.find(cmdId) ?: return
        val list = before.items(section)
        val index = list.indexOfFirst { it.id == itemId }
        val item = list.getOrNull(index) ?: return
        editItems(cmdId, section) { items -> items.removeItem(itemId) }
        doc.undo = UndoInfo(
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
        val before = doc.find(cmdId) ?: return
        val item = before.actions.findItem(itemId) ?: return
        val slot = before.actions.locateStep(itemId) ?: return
        editActions(cmdId) { items -> items.removeItem(itemId) }
        doc.undo = UndoInfo(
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
        val before = doc.find(cmdId) ?: return
        val parent = before.actions.findActionNode(parentId) ?: return
        val condition = if (branch == null) parent.conditions.firstOrNull { it.id == conditionId }
        else parent.branches.getOrNull(branch)?.conditions?.firstOrNull { it.id == conditionId }
        if (condition == null) return
        val slot = before.actions.locateCondition(conditionId) ?: return
        removeConditionItem(cmdId, parentId, branch, conditionId)
        doc.undo = UndoInfo(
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
        val before = doc.find(cmdId) ?: return false
        val source = before.actions.findActionNode(sourceId) ?: return false
        val origin = before.actions.locateStep(sourceId) ?: return false
        val moved = before.actions.moveActionTo(sourceId, targetParentId, targetBranch, targetIndex) ?: return false
        if (moved == before.actions) return false
        doc.update(cmdId) { cmd ->
            val updated = cmd.copy(actions = moved)
            if (updated.descriptionEdited) updated else updated.copy(desc = "")
        }
        doc.undo = UndoInfo(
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

    fun itemById(cmdId: Long, id: Long): CommandItem? = doc.find(cmdId)?.let {
        (it.triggers + it.conditions + it.actions).findItem(id)
    }
}
