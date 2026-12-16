package com.flowglass.demo.ui

import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.BuiltInVariables
import com.flowglass.engine.EnvironmentVariables
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.VariableName
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import com.flowglass.engine.methodhook.AppMethodCall
import com.flowglass.engine.methodhook.MethodExtraction
import com.flowglass.engine.methodhook.MethodExtractionSource
import com.flowglass.engine.methodhook.MethodHookNames

/**
 * One row offered by the variable picker and the management page.
 */
data class VariableOption(
    val name: String,
    val scope: VariableScope,
    val type: VariableType,
    val note: String,
    val value: String,
    val references: Int,
    val ownerId: Long? = null,
    val ownerItemId: Long? = null,
    val ownerTitle: String = "",
    val secret: Boolean = false,
    val ownerRuleId: String? = null,
)

object VariableCatalog {
    fun forEditor(
        state: AppState,
        cmdId: Long,
        context: VariablePickerContext? = null,
    ): List<VariableOption> = buildList {
        val cmd = context?.let { state.find(cmdId) }
        val available = if (cmd != null && context != null) {
            VariableAvailability.outputOwnerIds(cmd, context)
        } else null
        addAll(environmentVariables(state))
        addAll(builtins(state))
        addAll(
            outputs(state, cmdId).distinctBy { it.name to it.ownerId }.filter { option ->
                available == null || (option.ownerItemId != null && option.ownerItemId in available)
            },
        )
        if (context?.section != CommandSection.TRIGGERS) {
            addAll(
                methodExtractionOptions(state, cmdId).distinctBy { it.name to it.ownerId }.filter { option ->
                    available == null || (option.ownerItemId != null && option.ownerItemId in available)
                },
            )
        }
        state.localsOf(cmdId).forEach { local ->
            add(
                VariableOption(
                    name = local.name,
                    scope = VariableScope.LOCAL,
                    type = typeOf(local.type),
                    note = local.note,
                    value = displayValue(local.initial, typeOf(local.type)),
                    references = references(state, local.name, VariableScope.LOCAL, cmdId),
                    ownerId = cmdId,
                    ownerTitle = state.find(cmdId)?.title.orEmpty(),
                    secret = local.secret,
                ),
            )
        }
        addAll(globals(state))
    }.distinctBy { it.name to it.scope to it.ownerId }

    fun forManager(state: AppState): List<VariableOption> =
        managerEntries(state).distinctBy { Triple(it.name, it.scope, it.ownerRuleId ?: it.ownerId) }

    private fun managerEntries(state: AppState): List<VariableOption> = buildList {
        addAll(environmentVariables(state))
        addAll(builtins(state))
        addAll(outputs(state, null))
        addAll(methodExtractionOptions(state, null))
        state.engineRules.forEach { rule ->
            val owner = state.allCommands().firstOrNull { state.ruleIdFor(it.id) == rule.id }
            rule.locals.forEach { local ->
                add(
                    VariableOption(
                        name = local.name,
                        scope = VariableScope.LOCAL,
                        type = typeOf(local.type),
                        note = local.note,
                        value = displayValue(local.initial, typeOf(local.type)),
                        references = references(state, local.name, VariableScope.LOCAL, owner?.id),
                        ownerId = owner?.id,
                        ownerTitle = owner?.title.orEmpty(),
                        secret = local.secret,
                        ownerRuleId = rule.id,
                    ),
                )
            }
        }
        addAll(globals(state))
    }

    fun validateName(
        state: AppState,
        name: String,
        ownerId: Long?,
        scope: VariableScope,
        ignoreOwner: Long? = null,
        ignoreName: String? = null,
        ignoreItem: Long? = null,
    ): String? {
        VariableName.error(name)?.let { return it }
        if (BuiltInVariables.byName.containsKey(name)) return "名字已被占用：$name 是内置变量"
        if (methodCallExtractions(state).any { it.extraction.name == name }) {
            return "名字已被占用：$name 是应用方法调用提供的输出变量"
        }
        val sameRuleOnly = scope == VariableScope.OUTPUT
        // Validate all producers before the display catalog de-duplicates their names.
        val clash = managerEntries(state).firstOrNull {
            it.name == name && it.scope != VariableScope.BUILTIN && it.scope != VariableScope.ENV &&
                // Output names are unique per rule, not across the whole app.
                (it.scope != VariableScope.OUTPUT || !sameRuleOnly || it.ownerId == ownerId) &&
                !(ignoreItem != null && it.scope == scope && it.ownerId == ownerId && it.ownerItemId == ignoreItem) &&
                !(!sameRuleOnly && it.name == ignoreName && it.scope == scope && it.ownerId == ignoreOwner)
        }
        return if (clash != null) "名字已被占用：$name" else null
    }

    /**
     * 引用步骤数：一个步骤里重复写同一变量只算一次。`{名字}` 的归属与
     * VariableScopes.persisted 一致——同名局部遮蔽全局；显式 `rule.`/`global.` 始终按前缀归属。
     */
    fun references(state: AppState, name: String, scope: VariableScope, ownerId: Long?): Int {
        val bare = if (scope == VariableScope.ENV) null else "{$name}"
        val qualified = when (scope) {
            VariableScope.GLOBAL -> "{global.$name}"
            VariableScope.LOCAL -> "{rule.$name}"
            VariableScope.ENV -> "{env.$name}"
            else -> null
        }
        return state.allCommands().sumOf { cmd ->
            if (scope == VariableScope.LOCAL && ownerId != null && cmd.id != ownerId) 0
            else {
                // A same-named local makes the bare token resolve locally, so it is not a global reference.
                val bareShadowed = scope == VariableScope.GLOBAL &&
                    state.localsOf(cmd.id).any { it.name == name }
                val tokens = buildList {
                    if (bare != null && !bareShadowed) add(bare)
                    if (qualified != null) add(qualified)
                }
                (cmd.triggers + cmd.conditions + cmd.actions).allItems().count { item ->
                    tokens.any { item.parameter.contains(it) }
                }
            }
        }
    }

    fun typeLabel(type: VariableType): String = when (type) {
        VariableType.INT -> "整数"
        VariableType.BOOLEAN -> "真假"
        VariableType.TEXT -> "文本"
        VariableType.INT_LIST -> "整数列表"
        VariableType.BOOLEAN_LIST -> "真假列表"
        VariableType.TEXT_LIST -> "文本列表"
    }

    /** Token shown by the manager/detail UI for one catalogue entry. */
    fun displayToken(scope: VariableScope, name: String): String = when (scope) {
        VariableScope.ENV -> "{env.$name}"
        else -> "{$name}"
    }

    fun scopeLabel(scope: VariableScope): String = when (scope) {
        VariableScope.ENV -> "系统环境"
        VariableScope.BUILTIN -> "内置变量"
        VariableScope.OUTPUT -> "输出"
        VariableScope.LOCAL -> "局部"
        VariableScope.GLOBAL -> "全局"
    }

    fun token(name: String): String = "{$name}"

    private fun outputs(state: AppState, cmdId: Long?): List<VariableOption> = buildList {
        val commands = if (cmdId == null) state.allCommands() else listOfNotNull(state.find(cmdId))
        for (command in commands) {
            fun walk(items: List<CommandItem>) {
                for (item in items) {
                    val meta = item.typeId?.let { BuiltInComponents.registry().find(it) }
                    if (meta != null && meta.kind != com.flowglass.engine.ComponentKind.CONDITION) {
                        val bindings = if (item.outputs.isEmpty()) {
                            com.flowglass.engine.OutputCatalog.defaultBindings(meta)
                        } else item.outputs
                        for (binding in bindings) {
                            if (!binding.enabled) continue
                            val spec = com.flowglass.engine.OutputCatalog.spec(meta, binding.key) ?: continue
                            add(
                                VariableOption(
                                    name = binding.name,
                                    scope = VariableScope.OUTPUT,
                                    type = spec.type,
                                    note = "组件输出：${meta.name} · ${spec.label}",
                                    value = "运行时提供",
                                    references = references(state, binding.name, VariableScope.OUTPUT, null),
                                    ownerId = command.id,
                                    ownerItemId = item.id,
                                    ownerTitle = command.title,
                                ),
                            )
                        }
                    }
                    walk(item.conditions)
                    walk(item.children)
                    item.branches.forEach { branch -> walk(branch.conditions); walk(branch.children) }
                }
            }
            walk(command.triggers + command.conditions + command.actions)
        }
    }

    private fun environmentVariables(state: AppState): List<VariableOption> =
        EnvironmentVariables.all.map { spec ->
            VariableOption(
                name = spec.name,
                scope = VariableScope.ENV,
                type = spec.type,
                note = spec.description,
                value = "运行时读取",
                references = references(state, spec.name, VariableScope.ENV, null),
            )
        }

    private fun builtins(state: AppState): List<VariableOption> =
        BuiltInVariables.all.map { spec ->
            VariableOption(
                name = spec.name,
                scope = VariableScope.BUILTIN,
                type = spec.type,
                note = spec.description,
                value = "运行时提供",
                references = references(state, spec.name, VariableScope.BUILTIN, null),
            )
        }

    /** Extraction fields are dynamic outputs of the owning method-call trigger. */
    private fun methodExtractionOptions(state: AppState, cmdId: Long?): List<VariableOption> =
        methodCallExtractions(state, cmdId).map { (commandId, triggerItemId, owner, extraction) ->
            val name = MethodHookNames.normalizeExtractionName(extraction.name)
            val where = when (extraction.source) {
                MethodExtractionSource.ARGUMENT -> "参数 ${extraction.argIndex ?: "?"}"
                MethodExtractionSource.RESULT -> "返回值"
            }
            val path = extraction.path.trim()
            VariableOption(
                name = name,
                scope = VariableScope.OUTPUT,
                type = VariableType.TEXT,
                note = buildString {
                    append("应用方法调用「$owner」")
                    append("：$where")
                    if (path.isNotEmpty()) append(" · $path")
                },
                value = "运行时提供",
                references = references(state, name, VariableScope.OUTPUT, null),
                ownerId = commandId,
                ownerItemId = triggerItemId,
                ownerTitle = owner,
            )
        }

    private data class MethodCallExtraction(
        val commandId: Long,
        val triggerItemId: Long,
        val owner: String,
        val extraction: MethodExtraction,
    )

    /**
     * Method extractions belong to the command whose trigger declares them. Callers pass [cmdId]
     * when filling the editor picker; the manager and name validation pass null for the app-wide
     * scope. Enabled state is deliberately ignored: a disabled command keeps its definitions and
     * must still offer/edit them after it is switched back on.
     */
    private fun methodCallExtractions(state: AppState, cmdId: Long? = null): List<MethodCallExtraction> {
        val meta = BuiltInComponents.registry().find(AppMethodCall.TYPE_ID) ?: return emptyList()
        return state.allCommands()
            .filter { it.auto && (cmdId == null || it.id == cmdId) }
            .flatMap { command ->
                command.triggers
                    .filter { it.typeId == AppMethodCall.TYPE_ID }
                    .flatMap { trigger ->
                        runCatching { ParameterCodec.parseComponent(meta, trigger.parameter) }
                            .getOrNull()
                            ?.let { params ->
                                AppMethodCall.decodeExtractions(
                                    (params[AppMethodCall.KEY_EXTRACTIONS]
                                        as? kotlinx.serialization.json.JsonPrimitive)
                                        ?.takeIf { it.isString }?.content.orEmpty(),
                                )
                            }
                            .orEmpty()
                            .map { extraction ->
                                MethodCallExtraction(
                                    commandId = command.id,
                                    triggerItemId = trigger.id,
                                    owner = command.title,
                                    extraction = extraction,
                                )
                            }
                    }
            }
    }

    private fun globals(state: AppState): List<VariableOption> = state.engineGlobals.map { (name, value) ->
        val meta = state.engineGlobalMeta[name]
        VariableOption(
            name = name,
            scope = VariableScope.GLOBAL,
            type = typeOf(meta?.type),
            note = meta?.note.orEmpty(),
            value = displayValue(value, typeOf(meta?.type)),
            references = references(state, name, VariableScope.GLOBAL, null),
            secret = meta?.secret == true,
        )
    }

    private fun typeOf(raw: String?): VariableType =
        VariableType.fromStorage(raw) ?: VariableType.TEXT

    private fun displayValue(value: kotlinx.serialization.json.JsonElement, type: VariableType): String =
        runCatching {
            com.flowglass.engine.VariableValues.uiText(
                com.flowglass.engine.VariableValues.fromJson(value, type),
            )
        }.getOrElse { value.toString().removeSurrounding("\"") }
}
