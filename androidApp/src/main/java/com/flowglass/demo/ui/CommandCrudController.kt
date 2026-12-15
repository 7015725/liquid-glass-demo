package com.flowglass.demo.ui

import com.flowglass.engine.LegacyCommandMigration
import com.flowglass.engine.MatchMode
import com.flowglass.engine.Rule
import com.flowglass.engine.RuleDocument
import com.flowglass.engine.RuleType
import com.flowglass.engine.RunMode
import com.flowglass.engine.RunRuleParameter

/**
 * Owns command-level settings, CRUD, duplicate/delete undo, call-edge rewrites,
 * and the atomic document restore barrier.
 */
internal class CommandCrudController(
    private val doc: AppDocumentState,
    private val editorSession: EditorSessionController,
    private val execution: ExecutionController,
    private val snapshotDocument: () -> RuleDocument,
    private val clearTransferPayloads: () -> Unit,
    private val clearTransientOverlays: () -> Unit,
) {
    fun setEnabled(id: Long, on: Boolean) {
        val before = doc.find(id) ?: return
        if (before.enabled == on) return
        doc.update(id) { it.copy(enabled = on) }
        val after = doc.find(id) ?: before.copy(enabled = on)
        if (after.auto) {
            execution.fireLifecycleHook(
                after,
                if (on) ExecutionController.LifecycleHookEvent.ON_ENABLED else ExecutionController.LifecycleHookEvent.ON_DISABLED,
            )
        }
    }

    fun setTriggerMatch(id: Long, mode: MatchMode) =
        doc.update(id) { it.copy(triggerMatch = it.triggerMatch.copy(mode = mode)) }

    fun setTriggerWindow(id: Long, seconds: Int) =
        doc.update(id) { it.copy(triggerMatch = it.triggerMatch.copy(windowSeconds = seconds.coerceIn(1, 3600))) }

    fun setConditionMatch(id: Long, mode: MatchMode) =
        doc.update(id) { it.copy(conditionMatch = it.conditionMatch.copy(mode = mode)) }

    fun setRunMode(id: Long, mode: RunMode) =
        doc.update(id) { it.copy(runMode = mode) }

    fun setActionMode(id: Long, mode: com.flowglass.engine.ActionExecutionMode) =
        doc.update(id) { it.copy(actionMode = mode) }

    fun setRuleConcurrency(id: Long, concurrency: com.flowglass.engine.RuleConcurrency) =
        doc.update(id) { it.copy(ruleConcurrency = concurrency) }

    fun setQuitConfig(id: Long, quit: QuitConfig) =
        doc.update(id) { it.copy(quit = quit) }

    fun setHooksConfig(id: Long, hooks: HooksConfig) =
        doc.update(id) { it.copy(hooks = hooks) }

    fun setExecutionSide(id: Long, side: String) =
        doc.update(id) { it.copy(executionSide = side) }

    fun togglePin(id: Long) = doc.update(id) { it.copy(pinned = !it.pinned) }

    fun rename(id: Long, title: String): Boolean {
        val current = doc.find(id) ?: return false
        val oldTitle = current.title.trim()
        val newTitle = title.trim().ifBlank { current.title }
        if (newTitle == oldTitle) return true
        if (doc.allCommands().any { it.id != id && it.title.trim().equals(newTitle, ignoreCase = true) }) {
            // Call targets are names; a duplicate would make the edit bind to the first match.
            doc.editorNotice = "已有同名指令「$newTitle」，请换一个名称"
            return false
        }
        doc.update(id) { it.copy(title = newTitle) }
        if (oldTitle.isNotEmpty()) doc.rewriteCallTargets(oldTitle, newTitle)
        return true
    }

    fun duplicate(id: Long): Long? {
        val src = doc.find(id) ?: return null
        val l = doc.listFor(src.auto)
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
            id = newId(),
            title = doc.availableTitle("${src.title} 副本", src.auto),
            pinned = false,
            lastRun = "从未",
            triggers = copied(src.triggers),
            conditions = copied(src.conditions),
            actions = copied(src.actions),
            quit = src.quit.copy(
                triggers = copied(src.quit.triggers),
                conditions = copied(src.quit.conditions),
                actions = copied(src.quit.actions),
            ),
            hooks = HooksConfig(
                onEnabled = src.hooks.onEnabled.copy(actions = copied(src.hooks.onEnabled.actions)),
                onDisabled = src.hooks.onDisabled.copy(actions = copied(src.hooks.onDisabled.actions)),
                onDeleted = src.hooks.onDeleted.copy(actions = copied(src.hooks.onDeleted.actions)),
                onUpdated = src.hooks.onUpdated.copy(actions = copied(src.hooks.onUpdated.actions)),
                onStopped = src.hooks.onStopped.copy(actions = copied(src.hooks.onStopped.actions)),
                onStart = src.hooks.onStart.copy(actions = copied(src.hooks.onStart.actions)),
            ),
        )
        l.add(i + 1, copy)
        val sourceRule = doc.ruleIdFor(src.id)?.let { rid -> doc.engineRules.firstOrNull { it.id == rid } }
        val copyRuleId = LegacyCommandMigration.uuidForLegacyId(copy.id)
        // Build the canonical rule from the copied command, so component ids match the new tree
        // instead of pointing at the source command's nodes.
        val built = snapshotDocument().rules.firstOrNull { it.id == copyRuleId }
            ?: Rule(
                id = copyRuleId,
                name = copy.title,
                description = copy.desc,
                type = if (copy.auto) RuleType.AUTO else RuleType.MANUAL,
                enabled = copy.enabled,
                runMode = copy.runMode,
                triggerMatch = copy.triggerMatch,
                conditionMatch = copy.conditionMatch,
                executionSide = copy.executionSide,
            )
        doc.engineRules = doc.engineRules.filterNot { it.id == copyRuleId } +
            built.copy(locals = sourceRule?.locals.orEmpty())
        if (doc.engineUi.presentation[copyRuleId] == null) {
            doc.engineUi = doc.engineUi.copy(
                presentation = doc.engineUi.presentation + (copyRuleId to doc.presentationFor(copy)),
            )
        }
        return copy.id
    }

    fun delete(id: Long) {
        val src = doc.find(id) ?: return
        val callers = doc.allCommands().count { it.id != id && callsTitle(it, src.title.trim()) }
        if (callers > 0) {
            // Deleting a call target would leave dangling names that could later bind to a new
            // command with the same title. Make the dependency visible instead of guessing.
            doc.editorNotice = "有 $callers 条指令正在调用「${src.title}」，请先修改这些调用"
            return
        }
        // Normalize the edited title before capturing the undo snapshot.
        editorSession.closeForDeletion(id)
        val l = doc.listFor(src.auto)
        val i = l.indexOfFirst { it.id == id }
        val removed = l.removeAt(i)
        val ruleId = doc.ruleIdFor(id)
        val removedRule = ruleId?.let { rid -> doc.engineRules.firstOrNull { it.id == rid } }
        val removedPresentation = ruleId?.let { doc.engineUi.presentation[it] }
        if (ruleId != null) {
            doc.engineRules = doc.engineRules.filterNot { it.id == ruleId }
            doc.engineUi = doc.engineUi.copy(presentation = doc.engineUi.presentation - ruleId)
        }
        doc.undo = UndoInfo(removed, i, engineRule = removedRule, presentation = removedPresentation)
        if (removed.auto) {
            execution.fireLifecycleHook(removed, ExecutionController.LifecycleHookEvent.ON_DELETED)
        }
    }

    fun undoDelete() {
        val u = doc.undo ?: return
        val patch = u.patch
        if (patch != null) {
            doc.update(u.cmd.id) { patch(it).withClearedGeneratedDescription() }
        } else if (u.restoreCommand) {
            doc.update(u.cmd.id) { u.cmd }
        } else {
            val l = doc.listFor(u.cmd.auto)
            l.add(u.index.coerceIn(0, l.size), u.cmd)
        }
        u.engineRule?.let { rule ->
            if (doc.engineRules.none { it.id == rule.id }) doc.engineRules = doc.engineRules + rule
            u.presentation?.let { presentation ->
                doc.engineUi = doc.engineUi.copy(presentation = doc.engineUi.presentation + (rule.id to presentation))
            }
        }
        doc.undo = null
    }

    fun create(auto: Boolean): Cmd {
        val c = Cmd(
            newId(),
            auto,
            if (auto) Ic.Bolt else Ic.Tap,
            doc.availableTitle("", auto),
            "",
            actions = emptyList(),
            enabled = !auto,
            descriptionEdited = false,
        )
        doc.listFor(auto).add(0, c)
        editorSession.markNewCommand(c.id)
        // A command created in this process is a live document entry from this moment, not only
        // after the next load. Materialize the same canonical rule/presentation the mapper would
        // create, so local-variable add/edit and a run's write-back have an owner before the first
        // save. This never resurrects a deleted command: create() only runs for a new live entry.
        doc.ensureEngineRule(c)
        return c
    }

    /**
     * Replaces the whole in-memory document after an import/restore has been fully validated.
     * The restored ids are reserved before publishing: a backup from another install may carry
     * ids far above this process's counter, and the next allocation must not collide with them.
     */
    fun replaceWith(converted: PersistedAppState) {
        // Reserve ids first: allocation can fail, and that failure must not have cancelled the
        // running jobs or cleared the live document yet.
        reserveIds(converted)
        clearTransferPayloads()
        // 恢复屏障：先让旧世代失效并取消在途任务，再发布新文档。
        execution.cancelAllForRestore()
        doc.undo = null
        clearTransientOverlays()
        doc.autoCmds.clear(); doc.autoCmds.addAll(converted.autoCmds)
        doc.oneTaps.clear(); doc.oneTaps.addAll(converted.oneTaps)
        doc.logs.clear(); doc.logs.addAll(converted.logs)
        doc.engineRules = converted.engineRules
        doc.engineUi = converted.engineUi
        doc.engineGlobals = converted.engineGlobals
        doc.engineGlobalMeta = converted.engineGlobalMeta
        doc.running = converted.running
        doc.mode = converted.mode
        doc.engineStartedAt = converted.engineUi.startedAt
    }
}

internal fun AppDocumentState.availableTitle(base: String, auto: Boolean): String {
    val used = allCommands().mapTo(mutableSetOf()) { it.title.trim().lowercase() }
    val clean = base.trim().ifBlank { if (auto) "未命名指令" else "未命名一键指令" }
    if (clean.lowercase() !in used) return clean
    var index = 2
    while (true) {
        val candidate = "$clean $index"
        if (candidate.lowercase() !in used) return candidate
        index++
    }
}

internal fun callsTitle(command: Cmd, title: String): Boolean {
    fun walk(item: CommandItem): Boolean {
        val hit = item.typeId == "action.run_rule" && RunRuleParameter.fromDisplay(item.parameter).target.trim() == title
        return hit || item.children.any(::walk) || item.conditions.any(::walk) ||
            item.branches.any { branch -> branch.children.any(::walk) || branch.conditions.any(::walk) }
    }
    return command.actions.any(::walk)
}

/** Rename follows the title-based call edge so existing `action.run_rule` steps keep working. */
internal fun AppDocumentState.rewriteCallTargets(oldTitle: String, newTitle: String) {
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
