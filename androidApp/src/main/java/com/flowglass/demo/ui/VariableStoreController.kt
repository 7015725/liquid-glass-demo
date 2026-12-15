package com.flowglass.demo.ui

import android.content.Context
import android.widget.Toast
import com.flowglass.demo.system.exec.JavaCodeGate
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.VariableDefinition
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableScopes
import com.flowglass.engine.VariableType
import com.flowglass.engine.VariableValues
import kotlinx.serialization.json.JsonPrimitive

/**
 * Owns local/global variable CRUD, scope-safe variable renames across commands and scripts,
 * and runtime variable write-backs from the execution engine.
 */
internal class VariableStoreController(
    private val doc: AppDocumentState,
    private val managerVariables: () -> List<VariableOption>,
) {
    /** Optional hook notified whenever a global variable is renamed so external bindings stay in sync. */
    internal var onGlobalVariableRenamed: ((String, String) -> Unit)? = null
    private var variableRenameContext: Context? = null

    fun bindContext(context: Context) {
        variableRenameContext = context.applicationContext
    }

    /** Persisted rule locals plus globals, keyed by name; the trigger host evaluates conditions before a run. */
    fun persistedVariablesFor(engineRuleId: String): Map<String, Any?> {
        val rule = doc.engineRules.firstOrNull { it.id == engineRuleId } ?: return emptyMap()
        val globals = LinkedHashMap<String, Any?>()
        // Globals first: a same-named local shadows them, matching RunScopes.flattened().
        for ((name, json) in doc.engineGlobals) {
            val type = VariableType.fromStorage(doc.engineGlobalMeta[name]?.type) ?: continue
            // A value that does not match its declared type must not abort trigger dispatch for every rule.
            globals[name] = runCatching { VariableValues.fromJson(json, type) }.getOrNull() ?: continue
        }
        val locals = LinkedHashMap<String, Any?>()
        for (local in rule.locals) {
            val type = VariableType.fromStorage(local.type) ?: continue
            locals[local.name] = runCatching { VariableValues.fromJson(local.initial, type) }
                .getOrNull() ?: continue
        }
        // Same projection the rule body uses: bare names (local shadows global) plus explicit
        // `global.` / `rule.` aliases, so a top-level condition can use either spelling.
        return VariableScopes.persisted(globals, locals)
    }

    fun applyVariableDefinitions(
        ruleId: String,
        locals: List<VariableDefinition>,
        globals: List<VariableDefinition>,
    ) {
        if (locals.isNotEmpty()) {
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ruleId) rule else {
                    var definitions = rule.locals
                    val values = VariableValues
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
                        val next = LocalVariable(
                            name = definition.name,
                            type = definition.type.storageKey,
                            initial = initial,
                            resetEachRun = definition.resetEachRun,
                            note = previous?.note.orEmpty(),
                            secret = previous?.secret == true,
                        )
                        definitions = if (index >= 0) definitions.toMutableList().also { it[index] = next }
                        else definitions + next
                    }
                    rule.copy(locals = definitions)
                }
            }
        }
        if (globals.isNotEmpty()) {
            doc.engineGlobalMeta = doc.engineGlobalMeta + globals.associate { definition ->
                definition.name to (doc.engineGlobalMeta[definition.name]?.copy(
                    type = definition.type.storageKey,
                ) ?: GlobalVariableMeta(definition.type.storageKey))
            }
        }
    }

    fun applyVariableWrites(ruleId: String, ruleWrites: Map<String, Any?>, globalWrites: Map<String, Any?>) {
        if (ruleWrites.isNotEmpty()) {
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ruleId) rule else {
                    var locals = rule.locals
                    for ((name, value) in ruleWrites) {
                        val element = VariableValues.toJson(value)
                        val index = locals.indexOfFirst { it.name == name }
                        locals = if (index >= 0) locals.toMutableList().also {
                            it[index] = it[index].copy(initial = element)
                        } else locals + LocalVariable(
                            name = name, type = VariableValues.inferType(value).storageKey,
                            initial = element,
                        )
                    }
                    rule.copy(locals = locals)
                }
            }
        }
        if (globalWrites.isNotEmpty()) {
            doc.engineGlobals = doc.engineGlobals + globalWrites.mapValues {
                VariableValues.toJson(it.value)
            }
            doc.engineGlobalMeta = doc.engineGlobalMeta + globalWrites.keys.associateWith { name ->
                doc.engineGlobalMeta[name] ?: GlobalVariableMeta()
            }
        }
    }

    fun applyVariableDeletions(ruleId: String, deletedLocals: Set<String>, deletedGlobals: Set<String>) {
        if (deletedLocals.isNotEmpty()) {
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.filterNot { it.name in deletedLocals },
                )
            }
        }
        if (deletedGlobals.isNotEmpty()) {
            doc.engineGlobals = doc.engineGlobals - deletedGlobals
            doc.engineGlobalMeta = doc.engineGlobalMeta - deletedGlobals
        }
    }

    fun localsOf(cmdId: Long): List<LocalVariable> =
        doc.engineRules.firstOrNull { it.id == doc.ruleIdFor(cmdId) }?.locals.orEmpty()

    fun renameVariable(ownerId: Long?, oldName: String, newName: String, scope: VariableScope): Boolean {
        if (oldName == newName) return true
        if (scope != VariableScope.LOCAL && scope != VariableScope.GLOBAL) return false
        val ownerRuleId = if (scope == VariableScope.LOCAL) {
            ownerId?.let(doc::ruleIdFor) ?: return false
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
            val ruleId = doc.ruleIdFor(cmd.id)
            if (scope == VariableScope.LOCAL && ruleId != ownerRuleId) return@map cmd
            val locals = doc.engineRules.firstOrNull { it.id == ruleId }?.locals.orEmpty()
            renameTokens(
                cmd, oldName, newName, scope,
                locals.any { it.name == oldName }, locals.any { it.name == newName },
                onUnresolved = { unresolved = true },
            )
        }
        val renamedAuto = renamed(doc.autoCmds)
        val renamedOneTaps = renamed(doc.oneTaps)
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
        doc.autoCmds.clear()
        doc.autoCmds.addAll(renamedAuto)
        doc.oneTaps.clear()
        doc.oneTaps.addAll(renamedOneTaps)
        if (ownerRuleId != null) {
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ownerRuleId) rule else rule.copy(
                    locals = rule.locals.map { if (it.name == oldName) it.copy(name = newName) else it },
                )
            }
        } else if (scope == VariableScope.GLOBAL) {
            doc.engineGlobals = doc.engineGlobals.mapKeys { if (it.key == oldName) newName else it.key }
            doc.engineGlobalMeta = doc.engineGlobalMeta.mapKeys { if (it.key == oldName) newName else it.key }
            onGlobalVariableRenamed?.invoke(oldName, newName)
        }
        return true
    }

    fun deleteVariable(ownerId: Long?, name: String, scope: VariableScope, ownerRuleId: String? = null) {
        if (scope == VariableScope.LOCAL) {
            val targetRuleId = ownerRuleId ?: ownerId?.let(doc::ruleIdFor)
            if (ownerId != null && targetRuleId == null) return
            if (targetRuleId != null) {
                doc.engineRules = doc.engineRules.map { rule ->
                    if (rule.id != targetRuleId) rule
                    else rule.copy(locals = rule.locals.filterNot { it.name == name })
                }
            } else {
                // Only clean orphaned rules when any exist; avoid wiping live commands with the same local name.
                val liveRuleIds = (doc.autoCmds + doc.oneTaps).mapNotNull { doc.ruleIdFor(it.id) }.toSet()
                val hasOrphanMatch = doc.engineRules.any { rule ->
                    rule.id !in liveRuleIds && rule.locals.any { it.name == name }
                }
                doc.engineRules = doc.engineRules.map { rule ->
                    if (hasOrphanMatch && rule.id in liveRuleIds) rule
                    else rule.copy(locals = rule.locals.filterNot { it.name == name })
                }
            }
        } else if (scope == VariableScope.GLOBAL) {
            removeGlobal(name)
        }
    }

    fun setVariableType(ownerId: Long?, name: String, type: VariableType, scope: VariableScope) {
        if (scope == VariableScope.LOCAL && ownerId != null) {
            val ruleId = doc.ruleIdFor(ownerId) ?: return
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.map {
                        if (it.name == name) it.copy(type = type.storageKey) else it
                    },
                )
            }
        } else if (scope == VariableScope.GLOBAL) {
            val meta = doc.engineGlobalMeta[name] ?: GlobalVariableMeta()
            doc.engineGlobalMeta = doc.engineGlobalMeta + (name to meta.copy(type = type.storageKey))
        }
    }

    fun setVariableNote(ownerId: Long?, name: String, note: String, scope: VariableScope) {
        if (scope == VariableScope.LOCAL && ownerId != null) {
            val ruleId = doc.ruleIdFor(ownerId) ?: return
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.map { if (it.name == name) it.copy(note = note) else it },
                )
            }
        } else if (scope == VariableScope.GLOBAL) {
            val meta = doc.engineGlobalMeta[name] ?: GlobalVariableMeta()
            doc.engineGlobalMeta = doc.engineGlobalMeta + (name to meta.copy(note = note))
        }
    }

    fun setVariableValue(ownerId: Long?, name: String, value: String, scope: VariableScope) {
        val rawType = if (scope == VariableScope.LOCAL) {
            val ruleId = ownerId?.let(doc::ruleIdFor) ?: return
            doc.engineRules.firstOrNull { it.id == ruleId }?.locals?.firstOrNull { it.name == name }?.type
        } else if (scope == VariableScope.GLOBAL) {
            doc.engineGlobalMeta[name]?.type
        } else null
        val type = VariableType.fromStorage(rawType) ?: VariableType.TEXT
        val parsed = runCatching { VariableValues.parse(value, type) }.getOrNull() ?: return
        val json = VariableValues.toJson(parsed)
        if (scope == VariableScope.LOCAL && ownerId != null) {
            val ruleId = doc.ruleIdFor(ownerId) ?: return
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != ruleId) rule else rule.copy(
                    locals = rule.locals.map {
                        if (it.name == name) it.copy(initial = json) else it
                    },
                )
            }
        } else if (scope == VariableScope.GLOBAL) {
            doc.engineGlobals = doc.engineGlobals + (name to json)
            doc.engineGlobalMeta = doc.engineGlobalMeta + (name to (doc.engineGlobalMeta[name] ?: GlobalVariableMeta()))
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
    fun setVariableSecret(ownerId: Long?, name: String, secret: Boolean, scope: VariableScope) {
        if (scope == VariableScope.LOCAL) {
            val id = ownerId?.let(doc::ruleIdFor) ?: return
            doc.engineRules = doc.engineRules.map { rule ->
                if (rule.id != id) rule else rule.copy(
                    locals = rule.locals.map { if (it.name == name) it.copy(secret = secret) else it },
                )
            }
        } else if (scope == VariableScope.GLOBAL) {
            val prev = doc.engineGlobalMeta[name] ?: GlobalVariableMeta()
            doc.engineGlobalMeta = doc.engineGlobalMeta + (name to prev.copy(secret = secret))
        }
    }

    fun saveVariableEdits(
        original: VariableOption,
        name: String,
        type: VariableType,
        note: String,
        value: String,
        secret: Boolean = original.secret,
    ): String? {
        if (original.scope != VariableScope.LOCAL && original.scope != VariableScope.GLOBAL) {
            return "内置变量和输出变量不能在这里修改"
        }
        val current = managerVariables().firstOrNull {
            it.scope == original.scope && it.ownerId == original.ownerId && it.name == original.name
        } ?: return "变量已被删除，未保存"
        val conflict = "变量已在后台更新，保存冲突：请关闭后重新打开确认最新值"
        val typeChanged = type != original.type
        val noteChanged = note != original.note
        val valueChanged = value != original.value
        val secretChanged = secret != original.secret
        if (typeChanged && current.type != original.type && type != current.type) return conflict
        if (noteChanged && current.note != original.note && note != current.note) return conflict
        if (valueChanged && current.value != original.value && value != current.value) return conflict
        // A type change re-encodes the live value when the user did not edit it.
        val valueToWrite = if (valueChanged) value else current.value
        if (typeChanged || valueChanged) {
            val parseError = runCatching {
                VariableValues.parse(valueToWrite, type)
            }.exceptionOrNull()?.message
            if (parseError != null) return parseError
        }
        if (name != original.name) {
            val renamed = renameVariable(original.ownerId, original.name, name, original.scope)
            if (!renamed) return "改名未执行：存在无法安全判定的引用，请先手动消歧后重试"
        }
        if (typeChanged) setVariableType(original.ownerId, name, type, original.scope)
        if (noteChanged) setVariableNote(original.ownerId, name, note, original.scope)
        if (secretChanged) setVariableSecret(original.ownerId, name, secret, original.scope)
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
        fun javascript(source: String): String = rewriteJavaScriptVariableNames(
            source, ::resolve,
            rename = { renameName(it, actionTarget = false) }, onUnresolved = onUnresolved,
        )
        fun java(source: String): String {
            val context = variableRenameContext
            // A new source hash would otherwise treat pending imported Java as user-authored.
            if (context == null || JavaCodeGate.isPending(context, source.trim())) {
                if (oldName in source) onUnresolved()
                return source
            }
            return rewriteJavaHostVariableNames(
                source,
                rename = { raw, read -> renameName(raw, actionTarget = false, exactRead = read) },
                isUncertainRead = {
                    it != it.trim().removeSurrounding("{", "}") &&
                        (it.trim().removeSurrounding("{", "}").let { name ->
                            name == oldName || name == "global.$oldName" || name == "rule.$oldName"
                        })
                },
                onUnresolved = onUnresolved,
            )
        }
        fun item(value: CommandItem): CommandItem {
            val parameter = when (value.typeId) {
                "action.set_var" -> renameSetVariableParameter(
                    value.parameter,
                    { renameName(it, actionTarget = true) }, ::actionValue,
                )
                "action.script" -> rewriteJsonStrings(value.parameter, mapOf("script" to ::javascript))
                    ?: javascript(value.parameter)
                "action.root_shell" -> rewriteVariableTokens(value.parameter, ::resolve, RenameTokenMode.SHELL)
                "action.java_code" -> rewriteJsonStrings(value.parameter, mapOf("code" to ::java))
                    ?: java(value.parameter)
                "action.show_floating_tool" -> {
                    val meta = CommandCatalog.meta(value.typeId)
                    if (meta == null) {
                        rewriteVariableTokens(value.parameter, ::resolve)
                    } else {
                        val (tag, rawConfig) = com.flowglass.demo.system.floatingtool.FloatingToolManager
                            .parseShowParams(value.parameter)
                        val newTag = rewriteVariableTokens(tag, ::resolve)
                        val decoded = com.flowglass.engine.FloatingToolCodec.decodeOrDefault(rawConfig)
                        val rewritten = com.flowglass.engine.FloatingToolCodec.rewriteVariables(decoded) { text ->
                            rewriteVariableTokens(text, ::resolve)
                        }
                        ParameterCodec.formatComponent(
                            meta,
                            mapOf(
                                "tag" to JsonPrimitive(newTag),
                                "config" to JsonPrimitive(com.flowglass.engine.FloatingToolCodec.encode(rewritten)),
                            ),
                        )
                    }
                }
                else -> rewriteVariableTokens(value.parameter, ::resolve)
            }
            return value.copy(
                parameter = parameter,
                children = value.children.map(::item),
                conditions = value.conditions.map(::item),
                branches = value.branches.map { branch ->
                    branch.copy(
                        children = branch.children.map(::item),
                        conditions = branch.conditions.map(::item),
                        caseValue = rewriteVariableTokens(branch.caseValue, ::resolve),
                    )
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
        val id = doc.ruleIdFor(cmdId) ?: doc.find(cmdId)?.let(doc::ensureEngineRule) ?: run {
            doc.editorNotice = "这条指令还没有存档，先返回列表再进来就能编辑变量"
            return
        }
        val variableType = VariableType.fromStorage(type) ?: VariableType.TEXT
        val parsedJson = runCatching { VariableValues.toJson(VariableValues.parse(value, variableType)) }
            .getOrNull() ?: return
        doc.engineRules = doc.engineRules.map { rule ->
            if (rule.id != id) rule else {
                val index = rule.locals.indexOfFirst { it.name == name }
                val previous = rule.locals.getOrNull(index)
                val variable = if (previous != null) {
                    previous.copy(type = type, initial = parsedJson)
                } else {
                    LocalVariable(
                        name = name, type = type, initial = parsedJson,
                    )
                }
                val locals = if (index >= 0) rule.locals.toMutableList().also { it[index] = variable }
                else rule.locals + variable
                rule.copy(locals = locals)
            }
        }
    }

    fun removeLocal(cmdId: Long, name: String) {
        val id = doc.ruleIdFor(cmdId) ?: return
        doc.engineRules = doc.engineRules.map { rule ->
            if (rule.id != id) rule else rule.copy(locals = rule.locals.filterNot { it.name == name })
        }
    }

    fun setGlobal(name: String, value: String) {
        val meta = doc.engineGlobalMeta[name] ?: GlobalVariableMeta()
        val variableType = VariableType.fromStorage(meta.type) ?: VariableType.TEXT
        val parsedJson = runCatching { VariableValues.toJson(VariableValues.parse(value, variableType)) }
            .getOrNull() ?: return
        doc.engineGlobals = doc.engineGlobals + (name to parsedJson)
        doc.engineGlobalMeta = doc.engineGlobalMeta + (name to meta)
    }

    /** The quick-add buttons allocate at click time, not from the number of rows last drawn. */
    fun addEditorVariable(cmdId: Long, scope: VariableScope) {
        val prefix = when (scope) {
            VariableScope.LOCAL -> "var"
            VariableScope.GLOBAL -> "g"
            else -> return
        }
        val occupied = managerVariables().mapTo(mutableSetOf()) { it.name }
        var suffix = 1
        while ("$prefix$suffix" in occupied) suffix++
        createVariable(scope, cmdId, "$prefix$suffix", "text", "", "")
    }

    /** Creates a user variable from the management page without requiring the set-var action. */
    fun createVariable(
        scope: VariableScope,
        commandId: Long?,
        name: String,
        type: String,
        note: String,
        value: String,
        secret: Boolean = false,
    ) {
        val variableType = VariableType.fromStorage(type) ?: return
        val initial = VariableValues.toJson(
            VariableValues.parse(value, variableType),
        )
        when (scope) {
            VariableScope.OUTPUT -> return
            VariableScope.GLOBAL -> {
                if (name in doc.engineGlobals) return
                doc.engineGlobals = doc.engineGlobals + (name to initial)
                doc.engineGlobalMeta = doc.engineGlobalMeta + (
                    name to GlobalVariableMeta(type = variableType.storageKey, note = note, secret = secret)
                )
            }
            VariableScope.LOCAL -> {
                val command = commandId?.let(doc::find) ?: return
                val ruleId = doc.ensureEngineRule(command)
                doc.engineRules = doc.engineRules.map { rule ->
                    if (rule.id != ruleId || rule.locals.any { it.name == name }) rule else rule.copy(
                        locals = rule.locals + LocalVariable(
                            name = name,
                            type = variableType.storageKey,
                            initial = initial,
                            note = note,
                            secret = secret,
                        ),
                    )
                }
            }
            VariableScope.BUILTIN -> Unit
        }
    }

    fun removeGlobal(name: String) {
        doc.engineGlobals = doc.engineGlobals - name
        doc.engineGlobalMeta = doc.engineGlobalMeta - name
    }
}
