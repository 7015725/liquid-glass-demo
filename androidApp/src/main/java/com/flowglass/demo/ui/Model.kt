package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.ExecutionEngine
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.MatchMode
import com.flowglass.engine.OnError
import com.flowglass.engine.OutputBinding
import com.flowglass.engine.Rule
import com.flowglass.engine.RuleUiMetadata
import com.flowglass.engine.RunMode
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import com.flowglass.engine.log.TraceSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonElement

@Stable
class AppState internal constructor(saved: PersistedAppState?) {
    constructor() : this(null)

    private val doc = AppDocumentState(saved)
    private val variables = VariableStoreController(doc) { VariableCatalog.forManager(this) }
    private val treeEditor = CommandTreeEditor(doc, variables)
    private val execution = ExecutionController(doc, variables)
    private val editorSession = EditorSessionController(
        doc = doc,
        tree = treeEditor,
        availableTitle = doc::availableTitle,
        rewriteCallTargets = doc::rewriteCallTargets,
        onCommandUpdated = { updated ->
            execution.fireLifecycleHook(updated, ExecutionController.LifecycleHookEvent.ON_UPDATED)
        },
    )
    private val blockNavigator: EditorBlockNavigator get() = editorSession.blockNavigator
    private val commandCrud = CommandCrudController(
        doc = doc,
        editorSession = editorSession,
        execution = execution,
        snapshotDocument = { snapshot().toRuleDocument() },
        clearTransferPayloads = {
            pendingExportText = null
            pendingImportJson = null
            pendingShareJson = null
            sharingCmdId = null
        },
        clearTransientOverlays = {
            historyOpen = false
            menu = null
            renaming = null
            root = null
        },
    )

    // --- Execution binding ---
    fun bindExecutionContext(context: Context, traceSink: TraceSink? = null) {
        execution.bindExecutionContext(context, traceSink)
        val app = context.applicationContext
        variables.onGlobalVariableRenamed = { oldName, newName ->
            com.flowglass.demo.system.quicktile.QuickTileCoordinator.onGlobalVariableRenamed(app, oldName, newName)
        }
    }

    /** Persisted rule locals plus globals, keyed by name; the trigger host evaluates conditions before a run. */
    internal fun persistedVariablesFor(engineRuleId: String): Map<String, Any?> =
        variables.persistedVariablesFor(engineRuleId)

    internal fun bindExecutionEngine(engine: ExecutionEngine) =
        execution.bindExecutionEngine(engine)

    // --- Editor session & component draft ---
    var editing: Long?
        get() = editorSession.editing
        set(value) { editorSession.editing = value }
    var editorTitleDraft: String?
        get() = editorSession.editorTitleDraft
        set(value) { editorSession.editorTitleDraft = value }
    var actionEditingCmd: Long?
        get() = editorSession.actionEditingCmd
        set(value) { editorSession.actionEditingCmd = value }
    var actionEditing: Long?
        get() = editorSession.actionEditing
        set(value) { editorSession.actionEditing = value }
    var componentDraft: ComponentDraft?
        get() = editorSession.componentDraft
        set(value) { editorSession.componentDraft = value }
    internal val componentRawParameters: MultiParameterDraft?
        get() = editorSession.componentRawParameters
    internal var componentAuthorizationPage: Int?
        get() = editorSession.componentAuthorizationPage
        set(value) { editorSession.componentAuthorizationPage = value }
    var outputItemId: Long?
        get() = editorSession.outputItemId
        set(value) { editorSession.outputItemId = value }
    var storageError: String?
        get() = doc.storageError
        set(value) { doc.storageError = value }
    var editorNotice: String?
        get() = doc.editorNotice
        set(value) { doc.editorNotice = value }

    // --- File-picker & share transient payloads ---
    var pendingExportText by mutableStateOf<String?>(null)
    var pendingImportJson by mutableStateOf<String?>(null)
    var pendingShareJson by mutableStateOf<String?>(null)
    var sharingCmdId by mutableStateOf<Long?>(null)

    // --- Canonical engine sidecar state ---
    internal var engineRules: List<Rule>
        get() = doc.engineRules
        set(value) { doc.engineRules = value }
    internal var engineGlobals: Map<String, JsonElement>
        get() = doc.engineGlobals
        set(value) { doc.engineGlobals = value }
    internal var engineGlobalMeta: Map<String, GlobalVariableMeta>
        get() = doc.engineGlobalMeta
        set(value) { doc.engineGlobalMeta = value }
    internal var engineUi: RuleUiMetadata
        get() = doc.engineUi
        set(value) { doc.engineUi = value }

    // --- Block page navigation ---
    var blockPath: List<Long>
        get() = blockNavigator.blockPath
        set(value) { blockNavigator.blockPath = value }

    fun openEditor(id: Long) = editorSession.openEditor(id)
    fun canOpenBlock(id: Long): Boolean = blockNavigator.canOpenBlock(id)
    fun openBlock(id: Long) = blockNavigator.openBlock(id)
    fun backBlock() = blockNavigator.backBlock()
    fun gotoBlock(index: Int) = blockNavigator.gotoBlock(index)
    fun blockPathTo(blockId: Long): List<Long>? = blockNavigator.blockPathTo(blockId)
    fun openBlockAt(blockId: Long) = blockNavigator.openBlockAt(blockId)
    fun validBlockPath(path: List<Long>): List<Long> = blockNavigator.validBlockPath(path)
    fun closeEditor() = editorSession.closeEditor()
    fun setTitle(id: Long, text: String) = editorSession.setTitle(id, text)
    fun clearTitleDraft() = editorSession.clearTitleDraft()
    fun setDescription(id: Long, text: String) = editorSession.setDescription(id, text)
    fun setIcon(id: Long, ic: Ic) = editorSession.setIcon(id, ic)

    fun setIconId(id: Long, iconId: String?) = editorSession.setIconId(id, iconId)

    // --- Tree editing & component draft actions ---
    fun addChildItem(cmdId: Long, parentId: Long, branch: Int?, option: CommandOption) =
        treeEditor.addChildItem(cmdId, parentId, branch, option)
    fun addConditionItem(cmdId: Long, parentId: Long, branch: Int?, option: CommandOption) =
        treeEditor.addConditionItem(cmdId, parentId, branch, option)
    fun addBranch(cmdId: Long, parentId: Long, withCondition: Boolean) =
        treeEditor.addBranch(cmdId, parentId, withCondition)
    fun addCaseBranch(cmdId: Long, parentId: Long, caseValue: String = "") =
        treeEditor.addCaseBranch(cmdId, parentId, caseValue)
    fun setBranchCaseValue(cmdId: Long, parentId: Long, branch: Int, caseValue: String) =
        treeEditor.setBranchCaseValue(cmdId, parentId, branch, caseValue)
    fun setItemEnabled(cmdId: Long, itemId: Long, enabled: Boolean) =
        treeEditor.setItemEnabled(cmdId, itemId, enabled)
    fun setItemInverted(cmdId: Long, itemId: Long, invert: Boolean) =
        treeEditor.setItemInverted(cmdId, itemId, invert)
    fun setItemNote(cmdId: Long, section: CommandSection, itemId: Long, note: String) =
        treeEditor.setItemNote(cmdId, section, itemId, note)
    fun duplicateItem(cmdId: Long, section: CommandSection, itemId: Long): Long? =
        treeEditor.duplicateItem(cmdId, section, itemId)
    fun setActionsEnabled(cmdId: Long, itemIds: List<Long>, enabled: Boolean) =
        treeEditor.setActionsEnabled(cmdId, itemIds, enabled)
    fun removeActionsWithUndo(cmdId: Long, itemIds: List<Long>) =
        treeEditor.removeActionsWithUndo(cmdId, itemIds)
    fun wrapActionsInBlock(cmdId: Long, itemIds: List<Long>, blockTypeId: String = "block.if"): Long? =
        treeEditor.wrapActionsInBlock(cmdId, itemIds, blockTypeId)
    fun unwrapBlock(cmdId: Long, blockId: Long): Boolean =
        treeEditor.unwrapBlock(cmdId, blockId)
    fun removeBranch(cmdId: Long, parentId: Long, branch: Int) =
        treeEditor.removeBranch(cmdId, parentId, branch)
    fun addItem(cmdId: Long, section: CommandSection, option: CommandOption) =
        treeEditor.addItem(cmdId, section, option)
    fun replaceItem(cmdId: Long, section: CommandSection, itemId: Long, option: CommandOption) =
        treeEditor.replaceItem(cmdId, section, itemId, option)
    fun setItemOnError(cmdId: Long, section: CommandSection, itemId: Long, onError: OnError) =
        treeEditor.setItemOnError(cmdId, section, itemId, onError)
    fun setItemParameter(cmdId: Long, section: CommandSection, itemId: Long, text: String) =
        treeEditor.setItemParameter(cmdId, section, itemId, text)
    fun openComponentEditor(
        cmdId: Long,
        section: CommandSection,
        item: CommandItem,
        parentId: Long? = null,
        branch: Int? = null,
        customCommit: ((CommandItem) -> Unit)? = null,
    ): Boolean = editorSession.openComponentEditor(cmdId, section, item, parentId, branch, customCommit)
    fun startComponentDraft(
        cmdId: Long,
        section: CommandSection,
        option: CommandOption,
        parentId: Long? = null,
        branch: Int? = null,
        insertAfterId: Long? = null,
        customCommit: ((CommandItem) -> Unit)? = null,
    ): ComponentDraft = editorSession.startComponentDraft(
        cmdId, section, option, parentId, branch, insertAfterId, customCommit,
    )
    fun updateComponentDraft(item: CommandItem) = editorSession.updateComponentDraft(item)
    fun updateComponentOutputs(outputs: List<OutputBinding>) = editorSession.updateComponentOutputs(outputs)
    fun updateBlockOutputs(cmdId: Long, itemId: Long, outputs: List<OutputBinding>) =
        editorSession.updateBlockOutputs(cmdId, itemId, outputs)
    fun updateItemOutputs(
        cmdId: Long,
        section: CommandSection,
        itemId: Long,
        outputs: List<OutputBinding>,
    ) = editorSession.updateItemOutputs(cmdId, section, itemId, outputs)
    fun addComponentDirect(
        cmdId: Long,
        section: CommandSection,
        option: CommandOption,
        parentId: Long? = null,
        branch: Int? = null,
        insertAfterId: Long? = null,
    ): Long = editorSession.addComponentDirect(cmdId, section, option, parentId, branch, insertAfterId)
    fun cancelComponentDraft() = editorSession.cancelComponentDraft()
    fun saveComponentDraft(): Boolean = editorSession.saveComponentDraft()
    fun toggleCollapsed(cmdId: Long, itemId: Long) = treeEditor.toggleCollapsed(cmdId, itemId)

    // --- Variables & rule lookup ---
    internal fun ruleIdFor(cmdId: Long): String? = doc.ruleIdFor(cmdId)
    fun localsOf(cmdId: Long): List<LocalVariable> = variables.localsOf(cmdId)
    fun allCommands(): List<Cmd> = doc.allCommands()
    fun renameVariable(ownerId: Long?, oldName: String, newName: String, scope: VariableScope): Boolean =
        variables.renameVariable(ownerId, oldName, newName, scope)
    fun deleteVariable(ownerId: Long?, name: String, scope: VariableScope, ownerRuleId: String? = null) =
        variables.deleteVariable(ownerId, name, scope, ownerRuleId)
    fun setVariableType(ownerId: Long?, name: String, type: VariableType, scope: VariableScope) =
        variables.setVariableType(ownerId, name, type, scope)
    fun setVariableNote(ownerId: Long?, name: String, note: String, scope: VariableScope) =
        variables.setVariableNote(ownerId, name, note, scope)
    fun setVariableValue(ownerId: Long?, name: String, value: String, scope: VariableScope) =
        variables.setVariableValue(ownerId, name, value, scope)
    internal fun saveVariableEdits(
        original: VariableOption,
        name: String,
        type: VariableType,
        note: String,
        value: String,
        secret: Boolean = original.secret,
    ): String? = variables.saveVariableEdits(original, name, type, note, value, secret)
    fun setLocal(cmdId: Long, name: String, value: String, type: String = "text") =
        variables.setLocal(cmdId, name, value, type)
    fun removeLocal(cmdId: Long, name: String) = variables.removeLocal(cmdId, name)
    fun setGlobal(name: String, value: String) = variables.setGlobal(name, value)
    internal fun addEditorVariable(cmdId: Long, scope: VariableScope) =
        variables.addEditorVariable(cmdId, scope)
    fun createVariable(
        scope: VariableScope,
        commandId: Long?,
        name: String,
        type: String,
        note: String,
        value: String,
        secret: Boolean = false,
    ) = variables.createVariable(scope, commandId, name, type, note, value, secret)
    fun removeGlobal(name: String) = variables.removeGlobal(name)

    // --- Step move & delete with undo ---
    fun moveItem(cmdId: Long, section: CommandSection, itemId: Long, delta: Int) =
        treeEditor.moveItem(cmdId, section, itemId, delta)
    fun moveItemTo(cmdId: Long, section: CommandSection, itemId: Long, newIndex: Int) =
        treeEditor.moveItemTo(cmdId, section, itemId, newIndex)
    fun moveIntoPreviousBlock(cmdId: Long, itemId: Long) =
        treeEditor.moveIntoPreviousBlock(cmdId, itemId)
    fun moveOutOfBlock(cmdId: Long, itemId: Long) =
        treeEditor.moveOutOfBlock(cmdId, itemId)
    fun canMoveIntoPreviousBlock(cmdId: Long, itemId: Long): Boolean =
        treeEditor.canMoveIntoPreviousBlock(cmdId, itemId)
    fun removeItem(cmdId: Long, section: CommandSection, itemId: Long) =
        treeEditor.removeItem(cmdId, section, itemId)
    fun removeItemWithUndo(cmdId: Long, section: CommandSection, itemId: Long) =
        treeEditor.removeItemWithUndo(cmdId, section, itemId)
    fun removeActionItemWithUndo(cmdId: Long, itemId: Long) =
        treeEditor.removeActionItemWithUndo(cmdId, itemId)
    fun removeConditionItem(cmdId: Long, parentId: Long, branch: Int?, conditionId: Long) =
        treeEditor.removeConditionItem(cmdId, parentId, branch, conditionId)
    fun removeConditionItemWithUndo(cmdId: Long, parentId: Long, branch: Int?, conditionId: Long) =
        treeEditor.removeConditionItemWithUndo(cmdId, parentId, branch, conditionId)
    fun moveActionTo(
        cmdId: Long,
        sourceId: Long,
        targetParentId: Long?,
        targetBranch: Int?,
        targetIndex: Int,
    ): Boolean = treeEditor.moveActionTo(cmdId, sourceId, targetParentId, targetBranch, targetIndex)
    fun moveActionsTo(
        cmdId: Long,
        sourceIds: List<Long>,
        targetParentId: Long?,
        targetBranch: Int?,
        targetIndex: Int,
    ): Boolean = treeEditor.moveActionsTo(cmdId, sourceIds, targetParentId, targetBranch, targetIndex)
    fun moveStepTo(cmdId: Long, parentId: Long?, branch: Int?, itemId: Long, newIndex: Int) =
        treeEditor.moveStepTo(cmdId, parentId, branch, itemId, newIndex)

    // --- Engine & list filter state ---
    var running: Boolean
        get() = doc.running
        private set(value) { doc.running = value }
    var engineStartedAt: Long
        get() = doc.engineStartedAt
        private set(value) { doc.engineStartedAt = value }
    fun setEngineRunning(on: Boolean) = doc.setEngineRunning(on)
    var permissionsEpoch by mutableIntStateOf(0)
    var mode: Int
        get() = doc.mode
        set(value) { doc.mode = value }
    var accessibility by mutableStateOf(true)

    val autoCmds: SnapshotStateList<Cmd>
        get() = doc.autoCmds
    val oneTaps: SnapshotStateList<Cmd>
        get() = doc.oneTaps
    var autoFilter by mutableIntStateOf(0)
    internal var categoryNavigationRestored = false
    var autoCategoryId by mutableStateOf<String?>(null)
    var oneTapCategoryId by mutableStateOf<String?>(null)
    var onlyEnabled by mutableStateOf(false)
    internal var categoryCreatingAuto by mutableStateOf<Boolean?>(null)
    internal var categoryAssigningId by mutableStateOf<Long?>(null)
    internal var documentEpoch: Int
        get() = doc.documentEpoch
        private set(value) { doc.documentEpoch = value }

    val executing: SnapshotStateMap<Long, Int>
        get() = execution.executing
    val executionMessages: SnapshotStateMap<Long, String>
        get() = execution.executionMessages
    val lastRunSteps: SnapshotStateMap<Long, Map<Long, com.flowglass.demo.system.exec.StepResult>>
        get() = execution.lastRunSteps
    val logs: SnapshotStateList<RunLog>
        get() = doc.logs

    var query: String?
        get() = doc.query
        set(value) { doc.query = value }
    fun matches(c: Cmd): Boolean = doc.matches(c)
    fun itemById(cmdId: Long, id: Long): CommandItem? = treeEditor.itemById(cmdId, id)

    fun stopExecution(cmdId: Long) = execution.stopExecution(cmdId)
    fun cancelExecution(cmdId: Long) = execution.cancelExecution(cmdId)
    fun activeExecutionCount(cmdId: Long): Int = execution.activeExecutionCount(cmdId)

    // --- Overlays & settings ---
    var menu by mutableStateOf<MenuReq?>(null)
    var historyOpen by mutableStateOf(false)
    var selectedLog by mutableStateOf<RunLog?>(null)
    var renaming by mutableStateOf<Cmd?>(null)
    var undo: UndoInfo?
        get() = doc.undo
        set(value) { doc.undo = value }
    var settingsPage by mutableIntStateOf(0)
    internal var activeLogChannelId by mutableStateOf<String?>(null)
    internal var activeLogTraceId by mutableStateOf<String?>(null)
    internal var activeQuickPanelId by mutableStateOf<String?>(null)
    internal var activeQuickTileSlot by mutableIntStateOf(1)
    var root by mutableStateOf<RootInfo?>(null)

    // --- Command lookup, CRUD & restore ---
    fun listFor(auto: Boolean): MutableList<Cmd> = doc.listFor(auto)
    fun find(id: Long): Cmd? = doc.find(id)
    fun sorted(auto: Boolean): List<Cmd> = doc.sorted(auto)
    internal fun replaceWith(converted: PersistedAppState) = commandCrud.replaceWith(converted)
    fun setEnabled(id: Long, on: Boolean) = commandCrud.setEnabled(id, on)
    fun setTriggerMatch(id: Long, mode: MatchMode) = commandCrud.setTriggerMatch(id, mode)
    fun setTriggerWindow(id: Long, seconds: Int) = commandCrud.setTriggerWindow(id, seconds)
    fun setConditionMatch(id: Long, mode: MatchMode) = commandCrud.setConditionMatch(id, mode)
    fun setRunMode(id: Long, mode: RunMode) = commandCrud.setRunMode(id, mode)
    fun setActionMode(id: Long, mode: com.flowglass.engine.ActionExecutionMode) = commandCrud.setActionMode(id, mode)
    fun setRuleConcurrency(id: Long, concurrency: com.flowglass.engine.RuleConcurrency) = commandCrud.setRuleConcurrency(id, concurrency)
    fun setQuitConfig(id: Long, quit: QuitConfig) = commandCrud.setQuitConfig(id, quit)
    fun setHooksConfig(id: Long, hooks: HooksConfig) = commandCrud.setHooksConfig(id, hooks)
    fun setExecutionSide(id: Long, side: String) = commandCrud.setExecutionSide(id, side)
    fun togglePin(id: Long) = commandCrud.togglePin(id)
    fun rename(id: Long, title: String): Boolean = commandCrud.rename(id, title)
    fun duplicate(id: Long): Long? = commandCrud.duplicate(id)
    fun delete(id: Long) = commandCrud.delete(id)
    fun undoDelete() = commandCrud.undoDelete()
    fun create(auto: Boolean): Cmd = commandCrud.create(auto)

    // --- Execution dispatch ---
    suspend fun runAdHocActions(
        title: String,
        sourceCmdId: Long,
        actions: List<com.flowglass.engine.RuleComponent>,
        reason: String,
        capturedVariables: Map<String, Any?> = emptyMap(),
    ) = execution.runAdHocActions(title, sourceCmdId, actions, reason, capturedVariables)

    fun execute(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String = "手动执行",
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
    ): Job? = execution.execute(cmd, scope, reason, variables, readOnlyNames)

    fun executeSingleAction(
        cmd: Cmd,
        actionId: Long,
        scope: CoroutineScope,
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
    ): Job? = execution.executeSingleAction(cmd, actionId, scope, variables, readOnlyNames)

    fun triggerQuit(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?> = emptyMap(),
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
    ): Boolean = execution.triggerQuit(cmd, scope, reason, variables, readOnlyNames, traceId)

    fun executeWithPolicy(
        cmd: Cmd,
        scope: CoroutineScope,
        reason: String,
        variables: Map<String, Any?>,
        mode: RunMode,
        readOnlyNames: Set<String> = emptySet(),
        traceId: String? = null,
    ): Job? = execution.executeWithPolicy(cmd, scope, reason, variables, mode, readOnlyNames, traceId)

    fun recordSkippedRun(cmdId: Long, reason: String, detail: String) =
        execution.recordSkippedRun(cmdId, reason, detail)

    fun recordTriggerFailure(cmdId: Long, reason: String, detail: String) =
        execution.recordTriggerFailure(cmdId, reason, detail)
}
