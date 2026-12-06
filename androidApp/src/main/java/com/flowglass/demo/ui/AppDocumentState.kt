package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.flowglass.engine.ComponentPresentation
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LegacyCommandMigration
import com.flowglass.engine.Rule
import com.flowglass.engine.RulePresentation
import com.flowglass.engine.RuleType
import com.flowglass.engine.RuleUiMetadata
import kotlinx.serialization.json.JsonElement

/**
 * Shared Compose snapshot document state and canonical sidecar primitives.
 * Must be instantiated synchronously during [AppState] construction on the main thread.
 */
internal class AppDocumentState(saved: PersistedAppState?) {
    var running by mutableStateOf(saved?.running ?: true)
    /** Epoch millis the engine last started; persisted so 运行时长 survives recreation. */
    var engineStartedAt by mutableLongStateOf(saved?.engineUi?.startedAt ?: 0)
    var mode by mutableIntStateOf(saved?.mode ?: 1)

    val autoCmds: SnapshotStateList<Cmd> = mutableStateListOf<Cmd>().apply {
        addAll(
            saved?.autoCmds.orEmpty()
                .filterNot { it.isBlankDefaultDraft() }
                .map { it.withClearedGeneratedDescription() },
        )
    }
    val oneTaps: SnapshotStateList<Cmd> = mutableStateListOf<Cmd>().apply {
        addAll(
            saved?.oneTaps.orEmpty()
                .filterNot { it.isBlankDefaultDraft() }
                .map { it.withClearedGeneratedDescription() },
        )
    }
    val logs: SnapshotStateList<RunLog> = mutableStateListOf<RunLog>().apply {
        addAll(saved?.logs.orEmpty())
    }

    var engineRules by mutableStateOf<List<Rule>>(saved?.engineRules.orEmpty())
    var engineGlobals by mutableStateOf<Map<String, JsonElement>>(saved?.engineGlobals.orEmpty())
    var engineGlobalMeta by mutableStateOf<Map<String, GlobalVariableMeta>>(saved?.engineGlobalMeta.orEmpty())
    var engineUi by mutableStateOf(saved?.engineUi ?: RuleUiMetadata())

    var query by mutableStateOf<String?>(null)
    var undo by mutableStateOf<UndoInfo?>(null)
    var editorNotice by mutableStateOf<String?>(null)
    var storageError by mutableStateOf<String?>(null)

    /**
     * 文档世代：恢复/导入会整份替换规则和变量。旧世代的任务即使已经算完，也不能把结果写进
     * 新文档（同名 ruleId/cmdId 会命中新规则），更不能追加历史或刷新 lastRun。
     */
    var documentEpoch: Int = 0

    init {
        if (running && engineStartedAt == 0L) engineStartedAt = nowEpochMs()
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

    fun setEngineRunning(on: Boolean) {
        if (running == on) return
        running = on
        if (on) engineStartedAt = nowEpochMs()
    }

    fun listFor(auto: Boolean): MutableList<Cmd> = if (auto) autoCmds else oneTaps

    fun find(id: Long): Cmd? =
        autoCmds.firstOrNull { it.id == id } ?: oneTaps.firstOrNull { it.id == id }

    fun allCommands(): List<Cmd> = autoCmds + oneTaps

    /** Display order: pinned first, otherwise original order. */
    fun sorted(auto: Boolean): List<Cmd> = listFor(auto).sortedByDescending { it.pinned }

    fun matches(c: Cmd): Boolean {
        val q = query?.trim().orEmpty()
        return q.isEmpty() || c.title.contains(q, true) || c.desc.contains(q, true) ||
            (c.triggers + c.conditions + c.actions).allItems().any { it.display.contains(q, true) }
    }

    fun update(id: Long, f: (Cmd) -> Cmd) {
        for (l in arrayOf(autoCmds, oneTaps)) {
            val i = l.indexOfFirst { it.id == id }
            if (i >= 0) {
                l[i] = f(l[i])
                return
            }
        }
    }

    fun ruleIdFor(cmdId: Long): String? =
        engineUi.presentation.entries.firstOrNull { it.value.legacyId == cmdId }?.key

    /** Materializes the canonical owner for a live command using the mapper's stable rule ID. */
    fun ensureEngineRule(cmd: Cmd): String {
        ruleIdFor(cmd.id)?.let { return it }
        val ruleId = LegacyCommandMigration.uuidForLegacyId(cmd.id)
        if (engineRules.none { it.id == ruleId }) {
            engineRules = engineRules + Rule(
                id = ruleId,
                name = cmd.title,
                description = cmd.desc,
                type = if (cmd.auto) RuleType.AUTO else RuleType.MANUAL,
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

    fun presentationFor(cmd: Cmd): RulePresentation {
        val items = (cmd.triggers + cmd.conditions + cmd.actions).allItems()
        return RulePresentation(
            category = cmd.category,
            userCategoryId = cmd.userCategoryId,
            icon = cmd.iconString,
            pinned = cmd.pinned,
            lastRun = cmd.lastRun,
            descriptionEdited = cmd.descriptionEdited,
            legacyId = cmd.id,
            items = items.associate { it.id to ComponentPresentation(it.id, it.ic.name) },
            collapsed = items.filter { it.collapsed }.map { it.id },
        )
    }
}
